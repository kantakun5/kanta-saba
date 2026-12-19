// B-238 Wave C4: trader face-to-face unlock x 4-trader / max-21 equipment catalog
// and common mailbox purchase verification (2-Bot, live-test harness).
//
// Execution contract (Gate 3): run ONLY through
// distribution/scripts/b238-ephemeral-verify.ps1 (disposable isolated copy,
// fixed ports 1126/25578, full 11-asset-group restore between runs). Direct
// runs against shared slots (slot-*) are refused, and the wrapper sidecar
// (.b238-run.json with preflightPassed === true, restoreSha256Match === true
// and non-empty stagedJarSha256s) is mandatory - missing/invalid sidecar is
// an immediate FAIL before any bot joins. This scenario writes a structured
// case-evidence JSON next to the harness report:
//   <evidence>.b238-cases.json  (schemaVersion 1, design section 10.3 fields)
// Received (COMPLETED_CLAIMED) cases additionally read back V15
// claim_attempt_intents and claim-proofs.db (claimIntentPhaseBefore/After,
// restoreCheckpointId, restoreLedgerGeneration, assetManifestSha256,
// lineageVerified, claimOrPruneWrites, prunedDatSha256); unmeasured -> fail.
//
// Covered: locked-trader Step-1 rejection, face-to-face unlock for
// blocks/potion/food/weapons, catalog presence + list price for every SKU
// (20, or 21 when lifegame.public-purchase-enabled=true), two-step command
// purchases (/lounge buy + /lounge buy confirm, /kabu board buy ... confirm,
// /combat dummy confirm) settled into Core mail and claimed via /fugu claim,
// board size+instrument PDC identity (incl. auto -> ""), GUI-click purchases
// (fishing aquarium via blocks trader, alchemy furnace, cafe counter),
// training-dummy owned-union cap 2 (plan A, originKey union) + placement of 2,
// non-OP admin-dummy refusal and RCON admin grant, equipment sell protection.
//
// Message formats below were taken from the C1/C2 implementations
// (LoungeInstallationManager / MarketBoardManager / CombatEquipmentProvider /
// VillagerPurchaseService / FishingChestGui / CookingGui / MailboxClaimRunner).

import { spawnSync } from "node:child_process";
import crypto from "node:crypto";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";

export const budgetMs = 20 * 60 * 1000;

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const FUGU_CMD_GAP_MS = 11_000;
const PLUGIN_CMD_GAP_MS = 1_200;
const DUMMY_TAG = "fugu_combat_training_dummy";
const SCENARIO_START_MS = Date.now();

const CATALOG = [
  { traderId: "blocks", providerId: "fugu-lounge", skuKey: "EQ:fugu-lounge:billiards", displayName: "ビリヤード台", material: "dark_oak_slab", priceMinor: 1_500_000 },
  { traderId: "blocks", providerId: "fugu-lounge", skuKey: "EQ:fugu-lounge:darts", displayName: "ダーツボード", material: "target", priceMinor: 500_000 },
  { traderId: "blocks", providerId: "fugu-lounge", skuKey: "EQ:fugu-lounge:card_table", displayName: "カード卓", material: "spruce_slab", priceMinor: 800_000 },
  { traderId: "blocks", providerId: "fugu-lounge", skuKey: "EQ:fugu-lounge:poker_table", displayName: "ポーカー卓", material: "crimson_slab", priceMinor: 2_000_000 },
  { traderId: "blocks", providerId: "fugu-lounge", skuKey: "EQ:fugu-lounge:roulette_table", displayName: "ルーレット卓", material: "mangrove_slab", priceMinor: 2_000_000 },
  { traderId: "blocks", providerId: "fugu-lounge", skuKey: "EQ:fugu-lounge:blackjack_table", displayName: "ブラックジャック卓", material: "warped_slab", priceMinor: 2_000_000 },
  { traderId: "blocks", providerId: "fugu-lounge", skuKey: "EQ:fugu-lounge:life_game_table", displayName: "フグ人生ゲーム卓", material: "polished_blackstone_slab", priceMinor: 2_000_000, conditional: "lifegame" },
  { traderId: "blocks", providerId: "fugu-fishing", skuKey: "EQ:fugu-fishing:aquarium", displayName: "ガラス水槽キット", material: "light_blue_stained_glass", priceMinor: 500_000 },
  { traderId: "blocks", providerId: "fugu-fishing", skuKey: "EQ:fugu-fishing:gyotaku", displayName: "魚拓フレーム", material: "item_frame", priceMinor: 150_000 },
  { traderId: "blocks", providerId: "fugu-market", skuKey: "EQ:fugu-market:board_1x1", displayName: "壁掛け株価ボード（1×1）", material: "glow_item_frame", priceMinor: 100_000 },
  { traderId: "blocks", providerId: "fugu-market", skuKey: "EQ:fugu-market:board_2x2", displayName: "壁掛け株価ボード（2×2）", material: "glow_item_frame", priceMinor: 300_000 },
  { traderId: "blocks", providerId: "fugu-market", skuKey: "EQ:fugu-market:board_6x2", displayName: "壁掛け株価ボード（6×2）", material: "glow_item_frame", priceMinor: 800_000 },
  { traderId: "blocks", providerId: "fugu-market", skuKey: "EQ:fugu-market:board_2x6", displayName: "壁掛け株価ボード（2×6）", material: "glow_item_frame", priceMinor: 800_000 },
  { traderId: "blocks", providerId: "fugu-market", skuKey: "EQ:fugu-market:board_4x4", displayName: "壁掛け株価ボード（4×4）", material: "glow_item_frame", priceMinor: 1_000_000 },
  { traderId: "potion", providerId: "fugu-potions", skuKey: "EQ:fugu-potions:alchemy_cauldron", displayName: "禁断の錬金炉", material: "cauldron", priceMinor: 500_000 },
  { traderId: "food", providerId: "fugu-cooking", skuKey: "EQ:fugu-cooking:iron_skillet", displayName: "鉄フライパン", material: "paper", priceMinor: 50_000 },
  { traderId: "food", providerId: "fugu-cooking", skuKey: "EQ:fugu-cooking:cutting_board", displayName: "檜まな板＆包丁台", material: "paper", priceMinor: 50_000 },
  { traderId: "food", providerId: "fugu-cooking", skuKey: "EQ:fugu-cooking:stone_oven", displayName: "れんが石窯オーブン", material: "paper", priceMinor: 80_000 },
  { traderId: "food", providerId: "fugu-cooking", skuKey: "EQ:fugu-cooking:cafe_counter", displayName: "喫茶・スイーツ台", material: "paper", priceMinor: 40_000 },
  { traderId: "food", providerId: "fugu-cooking", skuKey: "EQ:fugu-cooking:smoker_hearth", displayName: "囲炉裏・燻製器", material: "paper", priceMinor: 60_000 },
  { traderId: "weapons", providerId: "fugu-combat", skuKey: "EQ:fugu-combat:training_dummy", displayName: "訓練かかし", material: "armor_stand", priceMinor: 50_000 },
];

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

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

function windowTitle(window) {
  const title = window && window.title;
  if (title == null) return "";
  if (typeof title === "string") return strip(title);
  let plain = "";
  try {
    plain = typeof title.toString === "function" ? title.toString() : "";
  } catch {
    plain = "";
  }
  let json = "";
  try {
    json = JSON.stringify(title);
  } catch {
    json = "";
  }
  return strip(`${plain} ${json}`);
}

function parseBalanceMinor(text) {
  const match = strip(text).match(/残高=([0-9,]+(?:\.[0-9]+)?)/);
  if (!match) throw new Error(`no balance in: ${strip(text)}`);
  return Math.round(Number(match[1].replaceAll(",", "")) * 100);
}

function parseBlobPriceMinor(blob) {
  const match = strip(blob).match(/価格[:：]\s*([0-9][0-9,]*(?:\.[0-9]+)?)/);
  if (!match) return null;
  return Math.round(Number(match[1].replaceAll(",", "")) * 100);
}

function normDisplayName(text) {
  // Registry equipment names (hiragana) vs provider item names (katakana) differ for
  // stone_oven ("れんが..." vs "レンガ..."); fold hiragana to katakana for matching.
  return String(text ?? "").replace(/[ぁ-ん]/g, (ch) => String.fromCharCode(ch.charCodeAt(0) + 0x60));
}

function extractQuoteId(text) {
  const s = strip(text);
  const patterns = [
    /confirm\s+([A-Za-z0-9_-]{8,64})/,
    /見積ID[:：]\s*([A-Za-z0-9_-]{8,64})/,
    /quoteId\s*[:=]\s*([A-Za-z0-9_-]{8,64})/i,
    /\b([0-9a-fA-F]{8}-[0-9a-fA-F-]{27,})\b/,
    /(?:見積|quote)[^A-Za-z0-9_-]{0,16}([A-Za-z0-9_-]{12,64})/i,
  ];
  for (const pattern of patterns) {
    const match = s.match(pattern);
    if (match) return match[1];
  }
  return null;
}

function extractChatId(text, label) {
  const match = strip(text).match(new RegExp(`${label}[:：]\\s*([A-Za-z0-9_-]+)`));
  return match ? match[1] : null;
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
  const py = path.join(os.tmpdir(), `fugu-b238-sql-${process.pid}.py`);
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

function assertVerify(serverHome) {
  // Gate 3 (P1-4): isolated ephemeral copies ONLY. Shared slots (slot-*,
  // plain 26.2) and production copies are refused outright.
  if (!serverHome) throw new Error("FUGU_SERVER is not set");
  const folder = path.basename(serverHome.replace(/[\\/]+$/, ""));
  if (
    serverHome.includes("コピー") ||
    serverHome.includes("26.2 - ") ||
    !/^b238-ephemeral(?:-[a-z0-9]+)+$/i.test(folder)
  ) {
    throw new Error(
      `refusing non-isolated server path (b238 ephemeral copy required, shared slot-* direct runs refused): ${serverHome}`
    );
  }
}

export async function run(ctx) {
  const serverHome = process.env.FUGU_SERVER;
  assertVerify(serverHome);
  const coreDb = path.join(serverHome, "plugins", "FuguCore", "fugu-core.db");
  const claimsDb = path.join(serverHome, "plugins", "FuguCore", "claim-proofs.db");
  const anchorPath = path.join(serverHome, "plugins", "FuguCore", "claim-proofs-anchor.json");
  const ordersDb = path.join(serverHome, "plugins", "FuguVillagerBridge", "equipment-orders.db");
  const loungeConfigPath = path.join(serverHome, "plugins", "FuguLounge", "config.yml");
  let lifegamePublic = false;
  try {
    const cfg = fs.readFileSync(loungeConfigPath, "utf8");
    const m = cfg.match(/public-purchase-enabled:\s*(true|false)/i);
    lifegamePublic = !!(m && m[1].toLowerCase() === "true");
  } catch {
    lifegamePublic = false;
  }
  const expectedCatalog = CATALOG.filter((row) => row.conditional !== "lifegame" || lifegamePublic);

  let sidecar = null;
  try {
    sidecar = JSON.parse(fs.readFileSync(path.join(serverHome, ".b238-run.json"), "utf8"));
  } catch {
    sidecar = null;
  }
  // Gate 3 (P1-4): the wrapper sidecar is mandatory. preflightPassed and
  // restoreSha256Match must be strictly true and stagedJarSha256s non-empty;
  // anything else is an immediate FAIL before any bot joins.
  const sidecarOk =
    !!sidecar &&
    sidecar.preflightPassed === true &&
    sidecar.restoreSha256Match === true &&
    !!sidecar.stagedJarSha256s &&
    typeof sidecar.stagedJarSha256s === "object" &&
    Object.keys(sidecar.stagedJarSha256s).length > 0;
  if (!sidecarOk) {
    throw new Error(
      `missing/invalid b238 wrapper sidecar (require .b238-run.json with preflightPassed===true, restoreSha256Match===true, non-empty stagedJarSha256s): ${path.join(serverHome, ".b238-run.json")}`
    );
  }
  if (process.env.FUGU_B238_RUN_ID && sidecar.runId && sidecar.runId !== process.env.FUGU_B238_RUN_ID) {
    throw new Error(
      `b238 sidecar runId mismatch: sidecar=${sidecar.runId} env=${process.env.FUGU_B238_RUN_ID}`
    );
  }

  const runId = process.env.FUGU_B238_RUN_ID || `standalone-${Date.now()}`;
  const bootId = process.env.FUGU_B238_SERVER_BOOT_ID || crypto.randomUUID().replaceAll("-", "");
  let gitHead = null;
  try {
    const { execFileSync } = await import("node:child_process");
    gitHead = execFileSync("git", ["rev-parse", "HEAD"], { encoding: "utf8" }).trim() || null;
  } catch {
    gitHead = null;
  }

  let bot1 = null;
  let bot2 = null;
  let trader = null;
  let window = null;
  let platform = null;
  let forceload = null;
  let placeSeq = 1;
  let placedDummies = 0;
  const chatHistory = new Map();
  const lastFuguCmdAt = new Map();
  const lastPluginCmdAt = new Map();
  const cases = [];
  const catalogChecks = [];
  let fuguViaCount = null;
  let loadedPluginsVerified = null;

  function historyOf(bot) {
    return chatHistory.get(bot.username) || [];
  }

  async function rcon(cmd) {
    return strip(await ctx.rcon.command(cmd));
  }

  async function gapWait(map, bot, gapMs) {
    const at = (map.get(bot.username) || 0) + gapMs;
    const wait = at - Date.now();
    if (wait > 0) await ctx.sleep(wait);
    map.set(bot.username, Date.now());
  }

  async function chatCmd(bot, text, matcher, { gapMap = lastPluginCmdAt, gapMs = PLUGIN_CMD_GAP_MS, timeoutMs = 20_000 } = {}) {
    await gapWait(gapMap, bot, gapMs);
    const wait = matcher ? ctx.bots.waitMessage(bot, (line) => matcher(strip(line)), timeoutMs) : null;
    bot.chat(text);
    return wait ? strip(await wait) : "";
  }

  async function collectCmd(bot, text, { gapMap = lastFuguCmdAt, gapMs = FUGU_CMD_GAP_MS, settleMs = 4_500 } = {}) {
    const mark = historyOf(bot).length;
    await gapWait(gapMap, bot, gapMs);
    bot.chat(text);
    await ctx.sleep(settleMs);
    return historyOf(bot).slice(mark);
  }

  async function balanceMinor(bot) {
    const line = await chatCmd(bot, "/fugu balance", (t) => t.includes("残高="), {
      gapMap: lastFuguCmdAt,
      gapMs: FUGU_CMD_GAP_MS,
      timeoutMs: 20_000,
    });
    return parseBalanceMinor(line);
  }

  async function ensureMinBalance(bot, minCoins) {
    let current = Math.round((await balanceMinor(bot)) / 100);
    for (let attempt = 0; attempt < 3 && current < minCoins; attempt += 1) {
      const add = Math.ceil((minCoins - current) * 1.3 + 5000);
      const out = await rcon(`fugujobs grant ${bot.username} ${add}`);
      ctx.note(`fugujobs grant ${bot.username} +${add} (attempt ${attempt + 1}): ${out.slice(0, 160)}`);
      try {
        await until(
          `${bot.username} balance >= ${minCoins}`,
          async () => {
            const bal = Math.round((await balanceMinor(bot)) / 100);
            current = bal;
            return bal >= minCoins ? true : null;
          },
          45_000,
          1_500
        );
      } catch (err) {
        ctx.note(`balance wait attempt ${attempt + 1} for ${bot.username}: ${String(err && err.message ? err.message : err)}`);
      }
    }
    if (current < minCoins) {
      throw new Error(`${bot.username} balance ${current} still < ${minCoins} after fugujobs grant retries`);
    }
    return current;
  }

  function countItem(bot, name) {
    return bot.inventory
      .items()
      .filter((item) => item && item.name === name)
      .reduce((sum, item) => sum + item.count, 0);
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

  async function waitUntil(label, fn, timeoutMs = 20_000) {
    return until(label, fn, timeoutMs, 250);
  }

  function uuidCandidates(bot) {
    const out = [];
    for (const candidate of [String((bot && bot.uuid) || "").toLowerCase(), offlineUuid(bot.username)]) {
      if (/^[0-9a-f-]{36}$/.test(candidate) && !out.includes(candidate)) out.push(candidate);
    }
    return out;
  }

  function isUnlockedDb(bot, traderId) {
    for (const uuid of uuidCandidates(bot)) {
      try {
        const rows = sqlJson(coreDb, "SELECT trader_id FROM trader_player_unlock WHERE player_id = ? AND trader_id = ?", [uuid, traderId]);
        if (rows.length > 0) return true;
      } catch {
        return false;
      }
    }
    return false;
  }

  function latestOrder(bot, skuKey) {
    for (const uuid of uuidCandidates(bot)) {
      try {
        const rows = sqlJson(
          ordersDb,
          "SELECT order_id, quote_id, core_operation_id, entitlement_id, state, option_arg, total_price_minor FROM equipment_orders WHERE player_uuid = ? AND sku_key = ? ORDER BY created_at_ms DESC LIMIT 1",
          [uuid, skuKey]
        );
        if (rows.length > 0) return rows[0];
      } catch {
        return null;
      }
    }
    return null;
  }

  async function waitOrderCompleted(bot, skuKey, timeoutMs = 30_000) {
    return until(
      `equipment order COMPLETED for ${skuKey}`,
      () => {
        const row = latestOrder(bot, skuKey);
        return row && row.state === "COMPLETED" ? row : null;
      },
      timeoutMs,
      1_000
    );
  }

  function opsEntryPresent(username) {
    try {
      const raw = fs.readFileSync(path.join(serverHome, "ops.json"), "utf8");
      const entries = JSON.parse(raw);
      return Array.isArray(entries) && entries.some((e) => e && String(e.name || "").toLowerCase() === username.toLowerCase());
    } catch {
      return true;
    }
  }

  function playerDatSha256(bot) {
    const candidates = [];
    for (const uuid of uuidCandidates(bot)) {
      candidates.push(
        path.join(serverHome, "world", "players", "data", `${uuid}.dat`),
        path.join(serverHome, "world", "playerdata", `${uuid}.dat`),
        path.join(serverHome, "playerdata", `${uuid}.dat`)
      );
    }
    for (const candidate of candidates) {
      try {
        if (fs.existsSync(candidate)) {
          return crypto.createHash("sha256").update(fs.readFileSync(candidate)).digest("hex");
        }
      } catch {
        return null;
      }
    }
    return null;
  }

  // ---- Gate 3 (P2-5): section 10.3 claim-evidence readback ------------------
  // Reads the V15 claim_attempt_intents row (fugu-core.db) and the
  // claim_proofs row (claim-proofs.db) for a received case, plus the anchor
  // file (claim-proofs-anchor.json) and the external restore ledger JSONL
  // (path from plugins/FuguCore/config.yml claim-proofs.external-ledger-path).
  // Never throws: unmeasured fields stay null/false and finalizeCase fails
  // the case (pass = false) for COMPLETED_CLAIMED outcomes.

  function readClaimIntent(attemptId, entitlementId) {
    if (attemptId) {
      const rows = sqlJson(
        coreDb,
        "SELECT claim_attempt_id, entitlement_id, operation_id, intent_phase, restore_checkpoint_id FROM claim_attempt_intents WHERE claim_attempt_id = ?",
        [attemptId]
      );
      if (rows.length > 0) return rows[0];
    }
    if (entitlementId) {
      const rows = sqlJson(
        coreDb,
        "SELECT claim_attempt_id, entitlement_id, operation_id, intent_phase, restore_checkpoint_id FROM claim_attempt_intents WHERE entitlement_id = ? ORDER BY created_at_utc DESC LIMIT 1",
        [entitlementId]
      );
      if (rows.length > 0) return rows[0];
    }
    return null;
  }

  function readClaimProof(attemptId, entitlementId) {
    if (attemptId) {
      const rows = sqlJson(
        claimsDb,
        "SELECT claim_attempt_id, entitlement_id, operation_id, stage, restore_checkpoint_id, saved_dat_sha256, pruned_dat_sha256 FROM claim_proofs WHERE claim_attempt_id = ?",
        [attemptId]
      );
      if (rows.length > 0) return rows[0];
    }
    if (entitlementId) {
      const rows = sqlJson(
        claimsDb,
        "SELECT claim_attempt_id, entitlement_id, operation_id, stage, restore_checkpoint_id, saved_dat_sha256, pruned_dat_sha256 FROM claim_proofs WHERE entitlement_id = ? ORDER BY created_at_utc DESC LIMIT 1",
        [entitlementId]
      );
      if (rows.length > 0) return rows[0];
    }
    return null;
  }

  function readAnchorAndLedger() {
    let anchor = null;
    try {
      anchor = JSON.parse(fs.readFileSync(anchorPath, "utf8"));
    } catch {
      anchor = null;
    }
    let ledgerEntry = null;
    try {
      const cfgText = fs.readFileSync(path.join(serverHome, "plugins", "FuguCore", "config.yml"), "utf8");
      const m = cfgText.match(/external-ledger-path:\s*"?([^"\n\r#]+?)"?\s*(?:#.*)?$/im);
      const rel = m ? m[1].trim() : "";
      if (rel) {
        const ledgerPath = path.isAbsolute(rel) ? rel : path.join(serverHome, rel);
        if (fs.existsSync(ledgerPath)) {
          const lines = fs
            .readFileSync(ledgerPath, "utf8")
            .split(/\r?\n/)
            .filter((l) => l.trim().length > 0);
          for (let i = lines.length - 1; i >= 0; i -= 1) {
            try {
              ledgerEntry = JSON.parse(lines[i]);
              break;
            } catch {
              // keep scanning backwards for the last parseable entry
            }
          }
        }
      }
    } catch {
      ledgerEntry = null;
    }
    const field = (entry, snake, camel) =>
      entry && entry[snake] !== undefined ? entry[snake] : entry && entry[camel] !== undefined ? entry[camel] : null;
    const generation = ledgerEntry ? field(ledgerEntry, "restore_ledger_generation", "restoreLedgerGeneration") : null;
    return {
      anchor,
      ledgerEntry,
      restoreCheckpointId: ledgerEntry ? field(ledgerEntry, "restore_checkpoint_id", "restoreCheckpointId") : null,
      restoreLedgerGeneration:
        generation !== null && generation !== undefined && Number.isInteger(Number(generation)) ? Number(generation) : null,
      assetManifestSha256: ledgerEntry ? field(ledgerEntry, "asset_manifest_sha256", "assetManifestSha256") : null,
    };
  }

  async function attachClaimEvidence(record) {
    try {
      const attemptId = record.claimAttemptId || null;
      const entitlementId = record.entitlementId || null;
      // PhaseBefore: first intent phase observed for this attempt.
      let intent = null;
      for (let i = 0; i < 20 && !intent; i += 1) {
        try {
          intent = readClaimIntent(attemptId, entitlementId);
        } catch {
          intent = null;
        }
        if (!intent) await ctx.sleep(250);
      }
      record.claimIntentPhaseBefore = intent ? intent.intent_phase || null : null;
      // Proof: poll until the PRUNED stage (with pruned hash) is visible.
      let proof = null;
      for (let i = 0; i < 30; i += 1) {
        try {
          proof = readClaimProof(attemptId, entitlementId);
        } catch {
          proof = null;
        }
        if (proof && proof.stage === "PRUNED" && proof.pruned_dat_sha256) break;
        await ctx.sleep(300);
      }
      // PhaseAfter + checkpoint: final intent/proof readback.
      let intentAfter = intent;
      try {
        intentAfter = readClaimIntent(attemptId, entitlementId) || intentAfter;
      } catch {
        // keep first observation
      }
      record.claimIntentPhaseAfter = intentAfter ? intentAfter.intent_phase || null : null;
      record.restoreCheckpointId =
        (intentAfter && intentAfter.restore_checkpoint_id) || (proof && proof.restore_checkpoint_id) || null;
      record.claimProofStage = proof ? proof.stage || null : null;
      const { anchor, restoreCheckpointId: ledgerCheckpoint, restoreLedgerGeneration, assetManifestSha256 } =
        readAnchorAndLedger();
      record.restoreLedgerGeneration = restoreLedgerGeneration;
      record.assetManifestSha256 = assetManifestSha256 || null;
      record.lineageVerified = !!(
        anchor &&
        ledgerCheckpoint &&
        record.restoreCheckpointId &&
        anchor.restore_checkpoint_id === record.restoreCheckpointId &&
        ledgerCheckpoint === record.restoreCheckpointId &&
        proof &&
        proof.restore_checkpoint_id === record.restoreCheckpointId
      );
      record.claimOrPruneWrites = !!(proof && (proof.stage === "CORE_CONFIRMED" || proof.stage === "PRUNED"));
      if (proof && proof.pruned_dat_sha256) {
        if (record.prunedDatSha256 && record.prunedDatSha256 !== proof.pruned_dat_sha256) {
          record.claimEvidencePrunedShaMismatch = true;
        } else {
          record.prunedDatSha256 = proof.pruned_dat_sha256;
        }
      }
      ctx.note(
        `claimEvidence ${record.caseId}: phaseBefore=${record.claimIntentPhaseBefore} phaseAfter=${record.claimIntentPhaseAfter} checkpoint=${record.restoreCheckpointId} ledgerGen=${record.restoreLedgerGeneration} manifest=${record.assetManifestSha256} lineage=${record.lineageVerified} writes=${record.claimOrPruneWrites} stage=${record.claimProofStage}`
      );
    } catch (err) {
      ctx.note(`claimEvidence ${record.caseId} readback failed (unmeasured): ${err && err.message ? err.message : err}`);
    }
    return record;
  }

  async function claimMailbox(bot) {
    const mark = historyOf(bot).length;
    await gapWait(lastFuguCmdAt, bot, FUGU_CMD_GAP_MS);
    bot.chat("/fugu claim");
    const donePattern = /郵便を \d+ 件受け取りました|mailbox empty|受け取り.*失敗|受け取れる郵便はありません|停止しています/;
    try {
      await until(
        `claim ${bot.username} completion`,
        () => historyOf(bot).slice(mark).some((l) => donePattern.test(l)),
        35_000,
        250
      );
      await ctx.sleep(300);
    } catch (err) {
      ctx.note(`claim ${bot.username} wait timed out: ${err && err.message ? err.message : err}`);
    }
    const lines = historyOf(bot).slice(mark);
    const joined = lines.join(" | ");
    ctx.note(`claim ${bot.username}: ${joined.slice(0, 400)}`);
    const attemptLine = lines.find((l) => /attempt=/.test(l)) || "";
    const attemptMatch = attemptLine.match(/attempt=([A-Za-z0-9_-]+)/);
    return { lines, joined, claimAttemptId: attemptMatch ? attemptMatch[1] : null };
  }

  async function equipByName(bot, itemName, excludeSlots = null) {
    const item = await until(
      `item ${itemName} equipable`,
      () => {
        const matches = bot.inventory.items().filter((i) => i && i.name === itemName);
        if (matches.length === 0) return null;
        if (excludeSlots && excludeSlots.size > 0) {
          const fresh = matches.find((i) => !excludeSlots.has(i.slot));
          if (fresh) return fresh;
        }
        return matches[matches.length - 1];
      },
      10_000,
      200
    );
    if (item.slot >= 36 && item.slot <= 44) {
      bot.setQuickBarSlot(item.slot - 36);
    } else {
      await bot.equip(item, "hand");
    }
    return item;
  }

  async function readSelectedItemPdc(bot, key) {
    return strip(
      await rcon(
        `data get entity ${bot.username} SelectedItem.components."minecraft:custom_data".PublicBukkitValues."${key}"`
      )
    );
  }

  async function readItemPdc(bot, itemName, key, excludeSlots = null) {
    await equipByName(bot, itemName, excludeSlots);
    await ctx.sleep(300);
    return readSelectedItemPdc(bot, key);
  }

  function newCase(partial) {
    const record = {
      runId,
      serverBootId: bootId,
      gitHead,
      targetDir: serverHome,
      preflightPassed: sidecar ? !!sidecar.preflightPassed : null,
      stagedJarSha256s: sidecar ? sidecar.stagedJarSha256s || null : null,
      loadedPluginsVerified: null,
      initialUnlockState: null,
      restoreSha256Match: sidecar ? !!sidecar.restoreSha256Match : null,
      fuguViaCount: null,
      caseId: partial.caseId,
      playerUuid: null,
      isOpBefore: null,
      isOpAfter: null,
      traderId: partial.traderId,
      skuKey: partial.skuKey,
      optionArg: partial.optionArg ?? "",
      quoteId: null,
      orderId: null,
      coreOperationId: null,
      entitlementId: null,
      claimAttemptId: null,
      savedDatSha256: null,
      prunedDatSha256: null,
      claimIntentPhaseBefore: null,
      claimIntentPhaseAfter: null,
      restoreCheckpointId: null,
      restoreLedgerGeneration: null,
      assetManifestSha256: null,
      lineageVerified: false,
      claimOrPruneWrites: false,
      claimProofStage: null,
      ledgerStatus: null,
      deliveryProofStatus: null,
      beforeBalance: null,
      afterBalance: null,
      claimedItemVerified: false,
      outcomeCode: null,
      pass: false,
      detail: "",
    };
    cases.push(record);
    return record;
  }

  function finalizeCase(record, bot) {
    record.playerUuid = uuidCandidates(bot)[0] || null;
    record.isOpAfter = opsEntryPresent(bot.username);
    record.fuguViaCount = fuguViaCount;
    record.loadedPluginsVerified = loadedPluginsVerified;
    record.pass = !!record.pass;
    // Gate 3 (P2-5, design 10.3): received cases are only a pass when every
    // structured claim-evidence field was independently read back and measured.
    if (record.outcomeCode === "COMPLETED_CLAIMED") {
      const measured =
        !!record.claimIntentPhaseBefore &&
        record.claimIntentPhaseAfter === "START_GRANTED" &&
        !!record.restoreCheckpointId &&
        Number.isInteger(record.restoreLedgerGeneration) &&
        record.restoreLedgerGeneration >= 0 &&
        /^[0-9a-f]{64}$/i.test(record.assetManifestSha256 || "") &&
        record.lineageVerified === true &&
        record.claimOrPruneWrites === true &&
        /^[0-9a-f]{64}$/i.test(record.prunedDatSha256 || "") &&
        !record.claimEvidencePrunedShaMismatch;
      if (!measured) record.pass = false;
    }
    ctx.note(
      `CASE ${record.caseId} pass=${record.pass} outcome=${record.outcomeCode} trader=${record.traderId} sku=${record.skuKey} option=${JSON.stringify(record.optionArg)} quote=${record.quoteId} order=${record.orderId} op=${record.coreOperationId} ent=${record.entitlementId} bal=${record.beforeBalance}->${record.afterBalance}`
    );
  }

  async function twoStepPurchase(opts) {
    const {
      caseId, traderId, skuKey, optionArg = "", bot, step1Cmd, makeStep2Cmd,
      successPred, itemName, expectedDebitMinor, pdcChecks = [],
    } = opts;
    const record = newCase({ caseId, traderId, skuKey, optionArg });
    record.playerUuid = uuidCandidates(bot)[0] || null;
    record.isOpBefore = opsEntryPresent(bot.username);
    record.initialUnlockState = isUnlockedDb(bot, traderId);
    const beforeBalance = await balanceMinor(bot);
    const beforeItem = countItem(bot, itemName);
    record.beforeBalance = beforeBalance;
    let step1Line = "";
    let step2Line = "";
    try {
      step1Line = await chatCmd(
        bot,
        step1Cmd,
        (t) =>
          successPred(t) ||
          extractQuoteId(t) !== null ||
          /購入できませんでした|購入確定に失敗|見積発行に失敗|INELIGIBLE|所有上限|TRADER_LOCKED|PURCHASES_DISABLED/.test(t),
        { timeoutMs: 25_000 }
      );
      ctx.note(`step1 ${caseId}: ${step1Line.slice(0, 300)}`);
      if (/購入できませんでした|見積発行に失敗|INELIGIBLE|所有上限/.test(step1Line) && !extractQuoteId(step1Line)) {
        const reason = (step1Line.match(/\(([^)]+)\)/) || [])[1] || step1Line.slice(0, 80);
        record.outcomeCode = "UNACCEPTED_REJECTED";
        record.detail = `step1 rejected: ${step1Line.slice(0, 300)} (reason=${reason})`;
        record.ledgerStatus = null;
        record.deliveryProofStatus = "UNACCEPTED_REJECTED";
        await ctx.sleep(1_200);
        record.afterBalance = await balanceMinor(bot);
        record.claimedItemVerified = false;
        record.pass = record.afterBalance === beforeBalance && countItem(bot, itemName) === beforeItem;
        // Expected-rejection cases are driven by opts.expectStep1Reject (below in wrappers);
        // for purchase cases a step1 rejection is a hard failure.
        if (!opts.expectStep1Reject) {
          record.pass = false;
          throw new Error(`step1 unexpectedly rejected (${caseId}): ${step1Line}`);
        }
        finalizeCase(record, bot);
        return record;
      }
      let quoteId = extractQuoteId(step1Line);
      if (!quoteId) {
        if (successPred(step1Line)) {
          quoteId = null; // single-step completion (not expected under B-238, tolerated)
          step2Line = step1Line;
        } else {
          throw new Error(`no quoteId in step1 reply (${caseId}): ${step1Line}`);
        }
      }
      record.quoteId = quoteId;
      if (quoteId) {
        step2Line = await chatCmd(bot, makeStep2Cmd(quoteId), (t) => successPred(t) || /購入できませんでした|失敗|見つかりません|一致しません/.test(t), {
          timeoutMs: 30_000,
        });
        ctx.note(`step2 ${caseId}: ${step2Line.slice(0, 300)}`);
        if (/購入できませんでした|失敗しました|見つかりません/.test(step2Line) && !successPred(step2Line)) {
          record.outcomeCode = step2Line.includes("見つかりません") ? "UNACCEPTED_REJECTED" : "HELD_RECONCILING_OR_QUARANTINED";
          record.detail = `step2 rejected: ${step2Line.slice(0, 300)}`;
          record.deliveryProofStatus = record.outcomeCode;
          await ctx.sleep(1_200);
          record.afterBalance = await balanceMinor(bot);
          record.pass = !opts.expectStep2Reject ? false : record.afterBalance === beforeBalance;
          if (!opts.expectStep2Reject) throw new Error(`step2 rejected (${caseId}): ${step2Line}`);
          finalizeCase(record, bot);
          return record;
        }
      }
      record.orderId = extractChatId(step2Line, "注文ID");
      record.entitlementId = extractChatId(step2Line, "郵便ID");
      const order = await waitOrderCompleted(bot, skuKey, 30_000).catch(() => latestOrder(bot, skuKey));
      if (order) {
        record.orderId = record.orderId || order.order_id || null;
        record.quoteId = record.quoteId || order.quote_id || null;
        record.coreOperationId = order.core_operation_id || null;
        record.entitlementId = record.entitlementId || order.entitlement_id || null;
        record.ledgerStatus = order.state || null;
        if (optionArg !== (order.option_arg ?? "")) {
          throw new Error(`order option_arg mismatch (${caseId}): db=${JSON.stringify(order.option_arg)} expected=${JSON.stringify(optionArg)}`);
        }
      }
      await ctx.sleep(1_200);
      record.afterBalance = await balanceMinor(bot);
      if (expectedDebitMinor != null && record.afterBalance !== beforeBalance - expectedDebitMinor) {
        throw new Error(
          `balance delta mismatch (${caseId}): ${beforeBalance} -> ${record.afterBalance}, want -${expectedDebitMinor}`
        );
      }
      const beforeSlots = new Set(bot.inventory.items().filter((i) => i && i.name === itemName).map((i) => i.slot));
      const claim = await claimMailbox(bot);
      record.claimAttemptId = claim.claimAttemptId;
      await waitUntil(`${itemName} claimed x${beforeItem + 1}`, () => countItem(bot, itemName) >= beforeItem + 1, 15_000);
      record.claimedItemVerified = true;
      record.savedDatSha256 = playerDatSha256(bot);
      await ctx.sleep(1_200);
      record.prunedDatSha256 = playerDatSha256(bot);
      await attachClaimEvidence(record);
      if (pdcChecks.length > 0) {
        await equipByName(bot, itemName, beforeSlots);
        await ctx.sleep(300);
        for (const check of pdcChecks) {
          const reply = await readSelectedItemPdc(bot, check.key);
          ctx.note(`pdc ${caseId} ${check.key} -> ${reply.slice(0, 300)}`);
          if (!check.expect(reply)) {
            throw new Error(`PDC check failed (${caseId} ${check.key}): ${reply}`);
          }
        }
      }
      record.outcomeCode = "COMPLETED_CLAIMED";
      record.deliveryProofStatus = "CLAIMED_VERIFIED";
      if (!record.ledgerStatus) record.ledgerStatus = "COMPLETED";
      record.pass = record.claimedItemVerified && record.afterBalance === beforeBalance - expectedDebitMinor;
      record.detail = `step1=${step1Line.slice(0, 160)} step2=${step2Line.slice(0, 200)} claim=${claim.joined.slice(0, 200)}`;
      finalizeCase(record, bot);
      return record;
    } catch (err) {
      if (!record.outcomeCode) record.outcomeCode = "STEP_FAILED";
      record.detail = String(err && err.message ? err.message : err).slice(0, 600);
      record.pass = false;
      try {
        if (record.afterBalance == null) record.afterBalance = await balanceMinor(bot).catch(() => null);
      } catch {
        record.afterBalance = null;
      }
      finalizeCase(record, bot);
      throw err;
    }
  }

  async function guiBuy(opts) {
    const { caseId, traderId, skuKey, optionArg = "", bot, win, displayName, material, priceMinor, itemName, pdcChecks = [] } = opts;
    const record = newCase({ caseId, traderId, skuKey, optionArg });
    record.playerUuid = uuidCandidates(bot)[0] || null;
    record.isOpBefore = opsEntryPresent(bot.username);
    record.initialUnlockState = isUnlockedDb(bot, traderId);
    try {
      const candidates = [];
      const findBuySlotOnPage = (targetWin, pageLabel) => {
        if (!targetWin || !Array.isArray(targetWin.slots)) return -1;
        const containerEnd = targetWin.inventoryStart ?? targetWin.slots.length - 36;
        const barBase = Math.max(0, containerEnd - 9);
        for (let i = 0; i < barBase; i += 1) {
          const s = targetWin.slots[i];
          if (!s || s.name !== material) continue;
          const blob = itemBlob(s);
          candidates.push(`${pageLabel}:${i}:${blob.slice(0, 120)}`);
          if (normDisplayName(blob).includes(normDisplayName(displayName)) && parseBlobPriceMinor(blob) === priceMinor) {
            return i;
          }
        }
        return -1;
      };
      let activeWin = bot.currentWindow || win;
      let slot = findBuySlotOnPage(activeWin, "cur");
      if (slot < 0) {
        for (let step = 0; step < 6 && activeWin && findPageArrowSlot(activeWin, "前のページ") >= 0; step += 1) {
          const prevWin = await clickPageArrow(bot, activeWin, "前のページ");
          if (!prevWin) break;
          activeWin = prevWin;
        }
        for (let page = 0; page < 6 && activeWin; page += 1) {
          slot = findBuySlotOnPage(activeWin, `p${page + 1}`);
          if (slot >= 0) break;
          if (findPageArrowSlot(activeWin, "次のページ") < 0) break;
          const nextWin = await clickPageArrow(bot, activeWin, "次のページ");
          if (!nextWin) break;
          activeWin = nextWin;
        }
      }
      if (slot < 0) {
        throw new Error(`GUI buy slot not found (${caseId} ${displayName} ${material} ${priceMinor}c); candidates=[${candidates.join(" | ")}]`);
      }
      const beforeBalance = await balanceMinor(bot);
      const beforeItem = countItem(bot, itemName);
      record.beforeBalance = beforeBalance;
      const mark = historyOf(bot).length;
      const startP = ctx.bots
        .waitMessage(bot, (t) => /購入中|購入手続き中|購入完了|購入が確定|失敗|購入できませんでした/.test(strip(t)), 15_000)
        .catch(() => null);
      await bot.clickWindow(slot, 0, 0);
      const startLine = await startP;
      ctx.note(`guiBuy start ${caseId}: ${startLine || "(none)"}`);
      const doneLine = await until(
        `gui purchase completion ${caseId}`,
        () => historyOf(bot).slice(mark).find((l) => /購入完了|購入が確定しました|決済|失敗|購入できませんでした|残高が足りません/.test(l)) || null,
        25_000,
        200
      );
      ctx.note(`guiBuy done ${caseId}: ${doneLine}`);
      if (/失敗|購入できませんでした|残高が足りません/.test(doneLine) && !/購入完了|購入が確定しました/.test(doneLine)) {
        throw new Error(`GUI purchase failed (${caseId}): ${doneLine}`);
      }
      if (bot.currentWindow) {
        try {
          await bot.closeWindow(bot.currentWindow);
        } catch {
          // ignore
        }
        await ctx.sleep(300);
      }
      const order = await waitOrderCompleted(bot, skuKey, 30_000).catch(() => latestOrder(bot, skuKey));
      if (order) {
        record.quoteId = order.quote_id || null;
        record.orderId = order.order_id || null;
        record.coreOperationId = order.core_operation_id || null;
        record.entitlementId = order.entitlement_id || null;
        record.ledgerStatus = order.state || null;
        if (optionArg !== (order.option_arg ?? "")) {
          throw new Error(`order option_arg mismatch (${caseId}): db=${JSON.stringify(order.option_arg)} expected=${JSON.stringify(optionArg)}`);
        }
      }
      await ctx.sleep(1_200);
      record.afterBalance = await balanceMinor(bot);
      if (record.afterBalance !== beforeBalance - priceMinor) {
        throw new Error(`balance delta mismatch (${caseId}): ${beforeBalance} -> ${record.afterBalance}, want -${priceMinor}`);
      }
      const beforeSlots = new Set(bot.inventory.items().filter((i) => i && i.name === itemName).map((i) => i.slot));
      const claim = await claimMailbox(bot);
      record.claimAttemptId = claim.claimAttemptId;
      await waitUntil(`${itemName} claimed x${beforeItem + 1}`, () => countItem(bot, itemName) >= beforeItem + 1, 15_000);
      record.claimedItemVerified = true;
      record.savedDatSha256 = playerDatSha256(bot);
      await ctx.sleep(1_200);
      record.prunedDatSha256 = playerDatSha256(bot);
      await attachClaimEvidence(record);
      if (pdcChecks.length > 0) {
        await equipByName(bot, itemName, beforeSlots);
        await ctx.sleep(300);
        for (const check of pdcChecks) {
          const reply = await readSelectedItemPdc(bot, check.key);
          ctx.note(`pdc ${caseId} ${check.key} -> ${reply.slice(0, 300)}`);
          if (!check.expect(reply)) {
            throw new Error(`PDC check failed (${caseId} ${check.key}): ${reply}`);
          }
        }
      }
      record.outcomeCode = "COMPLETED_CLAIMED";
      record.deliveryProofStatus = "CLAIMED_VERIFIED";
      if (!record.ledgerStatus) record.ledgerStatus = "COMPLETED";
      record.pass = record.claimedItemVerified && record.afterBalance === beforeBalance - priceMinor;
      record.detail = `gui slot=${slot} done=${doneLine} claim=${claim.joined.slice(0, 200)}`;
      finalizeCase(record, bot);
      return record;
    } catch (err) {
      if (!record.outcomeCode) record.outcomeCode = "STEP_FAILED";
      record.detail = String(err && err.message ? err.message : err).slice(0, 600);
      record.pass = false;
      try {
        if (record.afterBalance == null) record.afterBalance = await balanceMinor(bot).catch(() => null);
      } catch {
        record.afterBalance = null;
      }
      finalizeCase(record, bot);
      throw err;
    }
  }

  function findTrader(bot, uuid) {
    const want = String(uuid || "").toLowerCase();
    return Object.values(bot.entities || {}).find(
      (entity) =>
        entity &&
        String(entity.uuid || "").toLowerCase() === want &&
        String(entity.name || "").includes("villager")
    );
  }

  function vec(bot, x, y, z) {
    const Position = bot.entity.position.constructor;
    return new Position(x, y, z);
  }

  async function waitWindow(bot, timeoutMs = 20_000) {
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

  async function killVillagersNearPlatform() {
    if (!platform) return;
    await rcon(
      `execute in minecraft:overworld positioned ${platform.x1 + 3} ${platform.y + 1} ${platform.z1 + 2} run kill @e[type=minecraft:villager,distance=..14]`
    );
    trader = null;
    await ctx.sleep(500);
  }

  async function spawnTrader(traderId) {
    await killVillagersNearPlatform();
    await rcon(`op ${BOT1}`);
    const spawned = await chatCmd(
      bot1,
      `/fuguvillager spawn ${traderId}`,
      (t) => /スポーンしました|スポーンできません|使い方/.test(t),
      { timeoutMs: 20_000 }
    );
    if (!spawned.includes("スポーンしました")) throw new Error(`spawn ${traderId} failed: ${spawned}`);
    const uuid = (spawned.match(/uuid=([0-9a-fA-F-]{36})/) || [])[1];
    if (!uuid) throw new Error(`no trader uuid: ${spawned}`);
    trader = await until(`spawned ${traderId} entity`, () => findTrader(bot1, uuid) || null, 12_000, 250);
    await bot1.lookAt(trader.position.offset(0, 1, 0), true);
    await ctx.sleep(400);
    // Spawn setup is the only OP use; purchase cases below run as non-OP (isOpBefore=false).
    await rcon(`deop ${BOT1}`);
    return trader;
  }

  async function faceUnlock(traderId) {
    const mark = historyOf(bot1).length;
    const winP = waitWindow(bot1, 25_000);
    winP.catch(() => {});
    await bot1.activateEntity(trader);
    window = await winP;
    const title = windowTitle(window);
    if (!title.includes("Fugu村人")) throw new Error(`unexpected trader window (${traderId}): ${title}`);
    await ctx.sleep(800);
    const fresh = historyOf(bot1).slice(mark);
    ctx.note(`faceUnlock ${traderId}: ${fresh.join(" | ").slice(0, 400)}`);
    const unlocked = isUnlockedDb(bot1, traderId);
    if (!unlocked) {
      throw new Error(
        `face unlock did not persist for ${traderId}; chat=[${fresh.join(" | ")}] title=${title}`
      );
    }
    return window;
  }

  function findPageArrowSlot(win, label) {
    if (!win || !Array.isArray(win.slots)) return -1;
    const containerEnd = win.inventoryStart ?? win.slots.length - 36;
    const barBase = Math.max(0, containerEnd - 9);
    for (let i = barBase; i < containerEnd; i += 1) {
      const s = win.slots[i];
      if (s && s.name === "arrow" && itemBlob(s).includes(label)) {
        return i;
      }
    }
    return -1;
  }

  async function clickPageArrow(bot, win, label) {
    const activeWin = bot.currentWindow || win;
    const arrowSlot = findPageArrowSlot(activeWin, label);
    if (arrowSlot < 0) return null;
    const winP = waitWindow(bot, 8_000).catch(() => null);
    await bot.clickWindow(arrowSlot, 0, 0);
    const opened = await winP;
    await ctx.sleep(400);
    const nextWin = bot.currentWindow || opened || activeWin;
    if (bot === bot1 && nextWin) window = nextWin;
    return nextWin;
  }

  async function checkCatalog(traderId, win, bot) {
    const blobs = [];
    let currentWin = bot.currentWindow || win;
    for (let page = 0; page < 6 && currentWin; page += 1) {
      const containerEnd = currentWin.inventoryStart ?? currentWin.slots.length - 36;
      const barBase = Math.max(0, containerEnd - 9);
      for (let i = 0; i < barBase; i += 1) {
        const s = currentWin.slots[i];
        if (s && s.name && s.name !== "barrier") {
          blobs.push({ page, slot: i, material: s.name, blob: itemBlob(s) });
        }
      }
      if (findPageArrowSlot(currentWin, "次のページ") < 0) break;
      const nextWin = await clickPageArrow(bot, currentWin, "次のページ");
      if (!nextWin) break;
      currentWin = nextWin;
    }
    const rows = expectedCatalog.filter((row) => row.traderId === traderId);
    const missing = [];
    for (const row of rows) {
      const guiHit = blobs.find(
        (entry) =>
          entry.material === row.material &&
          normDisplayName(entry.blob).includes(normDisplayName(row.displayName)) &&
          parseBlobPriceMinor(entry.blob) === row.priceMinor
      );
      let dbHit = null;
      for (const uuid of uuidCandidates(bot1)) {
        try {
          const found = sqlJson(
            ordersDb,
            "SELECT sku_key, unit_price_minor FROM equipment_quotes WHERE player_uuid = ? AND sku_key = ? AND unit_price_minor = ? ORDER BY created_at_ms DESC LIMIT 1",
            [uuid, row.skuKey, row.priceMinor]
          );
          if (found.length > 0) {
            dbHit = found[0];
            break;
          }
        } catch {
          dbHit = null;
        }
      }
      const pass = !!guiHit || !!dbHit;
      catalogChecks.push({
        traderId: row.traderId,
        providerId: row.providerId,
        skuKey: row.skuKey,
        displayName: row.displayName,
        expectedPriceMinor: row.priceMinor,
        observedPriceMinor: guiHit ? parseBlobPriceMinor(guiHit.blob) : dbHit ? Number(dbHit.unit_price_minor) : null,
        source: guiHit ? "gui-blob" : dbHit ? "equipment_quotes" : "none",
        pass,
      });
      if (!pass) missing.push(row.skuKey);
    }
    return missing;
  }

  async function waitBlock(bot, x, y, z, expectedName, timeoutMs = 12_000) {
    return until(
      `block ${expectedName} at ${x} ${y} ${z}`,
      () => {
        const block = bot.blockAt(vec(bot, x, y, z));
        return block && block.name === expectedName ? block : null;
      },
      timeoutMs,
      200
    );
  }

  async function placeHeldDummy(x, y, z) {
    await rcon(`tp ${BOT1} ${x + 0.5} ${y} ${z + 0.5} 180 0`);
    await ctx.sleep(300);
    await equipByName(bot1, "armor_stand");
    const block = await waitBlock(bot1, x, y - 1, z, "stone");
    await bot1.lookAt(block.position.offset(0.5, 1.0, 0.5), true);
    await ctx.sleep(250);
    placeSeq += 1;
    bot1._client.write("block_place", {
      hand: "main_hand",
      location: block.position,
      direction: 1,
      cursorX: 0.5,
      cursorY: 1.0,
      cursorZ: 0.5,
      insideBlock: false,
      worldBorderHit: false,
      sequence: placeSeq,
    });
    placedDummies += 1;
    const want = placedDummies;
    await until(
      `training dummy entity #${want} placed`,
      async () => {
        const reply = await rcon(
          `execute in minecraft:overworld if entity @e[tag=${DUMMY_TAG},x=${platform.x1},y=${platform.y - 1},z=${platform.z1},dx=10,dy=4,dz=6]`
        );
        // execute-if with a selector succeeds when at least one matches; count via a second probe is
        // unnecessary because each placement consumes one armor_stand from the inventory.
        return /passed|成功/i.test(reply) && countItem(bot1, "armor_stand") === 2 - want ? true : null;
      },
      12_000,
      400
    );
    return `placed dummy #${want} at ${x} ${y} ${z}`;
  }

  function writeCasesJson() {
    const evidencePath = process.env.FUGU_EVIDENCE;
    if (!evidencePath) return null;
    const outPath = evidencePath.replace(/\.json$/i, "") + ".b238-cases.json";
    const doc = {
      schemaVersion: 1,
      scenario: "b238-trader-3d-unlock-catalog",
      runId,
      serverBootId: bootId,
      gitHead,
      targetDir: serverHome,
      preflightPassed: sidecar ? !!sidecar.preflightPassed : null,
      restoreSha256Match: sidecar ? !!sidecar.restoreSha256Match : null,
      stagedJarSha256s: sidecar ? sidecar.stagedJarSha256s || null : null,
      loadedPluginsVerified,
      fuguViaCount,
      lifegamePublicPurchaseEnabled: lifegamePublic,
      expectedCatalogCount: expectedCatalog.length,
      catalogChecks,
      cases,
      summary: {
        catalogPassed: catalogChecks.filter((c) => c.pass).length,
        catalogTotal: catalogChecks.length,
        casesPassed: cases.filter((c) => c.pass).length,
        casesTotal: cases.length,
      },
      finishedAt: new Date().toISOString(),
    };
    fs.writeFileSync(outPath, JSON.stringify(doc, null, 2) + "\n", "utf8");
    return outPath;
  }

  try {
    await ctx.step(
      "join, arena, funding, dummy backfill scan",
      async () => {
        bot1 = await ctx.bots.join(BOT1, 90_000);
        bot2 = await ctx.bots.join(BOT2, 90_000);
        for (const bot of [bot1, bot2]) {
          chatHistory.set(bot.username, []);
          bot.on("messagestr", (msg) => {
            const line = strip(msg);
            if (line) historyOf(bot).push(line);
          });
        }
        bot1.physicsEnabled = false;
        bot2.physicsEnabled = false;
        await rcon(`gamemode survival ${BOT1}`);
        await rcon(`gamemode survival ${BOT2}`);
        await rcon(`effect give ${BOT1} minecraft:slow_falling 1000000 0 true`);
        await rcon(`effect give ${BOT2} minecraft:slow_falling 1000000 0 true`);
        await rcon(`effect give ${BOT1} minecraft:resistance 1000000 4 true`);
        await rcon(`effect give ${BOT2} minecraft:resistance 1000000 4 true`);
        await rcon(`clear ${BOT1}`);
        await rcon(`clear ${BOT2}`);
        // Both bots must start non-OP for the isOpBefore/isOpAfter evidence.
        await rcon(`deop ${BOT1}`);
        await rcon(`deop ${BOT2}`);

        const spots = [
          [34000, 200, 34000],
          [34000, 160, 34000],
          [35000, 200, 35000],
        ];
        let spot = null;
        for (const [x, y, z] of spots) {
          await rcon(`execute in minecraft:overworld run forceload add ${x} ${z}`);
          forceload = { x, z };
          await ctx.sleep(500);
          const feet = strip(await rcon(`execute in minecraft:overworld if block ${x} ${y} ${z} minecraft:air`));
          const below = strip(await rcon(`execute in minecraft:overworld if block ${x} ${y - 1} ${z} minecraft:air`));
          if (/passed|成功/i.test(feet) && /passed|成功/i.test(below)) {
            spot = { x, y, z };
            break;
          }
          await rcon(`execute in minecraft:overworld run forceload remove ${x} ${z}`);
          forceload = null;
        }
        if (!spot) throw new Error("no clear spot for the B-238 arena");
        platform = { x1: spot.x - 2, y: spot.y - 1, z1: spot.z - 2, x2: spot.x + 5, z2: spot.z + 2 };
        await rcon(
          `execute in minecraft:overworld run fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:stone`
        );
        await rcon(
          `execute in minecraft:overworld positioned ${platform.x1 + 3} ${platform.y + 1} ${platform.z1 + 2} run kill @e[type=minecraft:villager,distance=..14]`
        );
        await rcon(`tp ${BOT1} ${spot.x + 0.5} ${spot.y} ${spot.z + 0.5}`);
        await rcon(`tp ${BOT2} ${spot.x + 1.5} ${spot.y} ${spot.z + 0.5}`);
        await ctx.sleep(800);

        const scanReply = await rcon("combat admin dummy-backfill-scan");
        ctx.note(`dummy-backfill-scan -> ${scanReply.slice(0, 300)}`);
        await ensureMinBalance(bot1, 400_000);
        return `arena=${spot.x} ${spot.y} ${spot.z} lifegamePublic=${lifegamePublic} expectedSKUs=${expectedCatalog.length} isOp1=${opsEntryPresent(BOT1)} isOp2=${opsEntryPresent(BOT2)}`;
      },
      240_000
    );

    // ---- blocks (Tobii): locked rejection, face unlock, catalog, purchases ----
    await ctx.step(
      "blocks: locked rejection before face unlock",
      async () => {
        await spawnTrader("blocks");
        const record = await twoStepPurchase({
          caseId: "blocks-lounge-billiards-locked",
          traderId: "blocks",
          skuKey: "EQ:fugu-lounge:billiards",
          bot: bot1,
          step1Cmd: "/lounge buy billiards",
          makeStep2Cmd: (quoteId) => `/lounge buy confirm ${quoteId}`,
          successPred: (t) => /決済完了|購入完了/.test(t),
          itemName: "dark_oak_slab",
          expectedDebitMinor: 1_500_000,
          expectStep1Reject: true,
        });
        if (!record.pass) throw new Error(`locked rejection case did not pass: ${record.detail}`);
        return `locked step1 rejected, balance/items unchanged (${record.detail.slice(0, 160)})`;
      },
      180_000
    );

    await ctx.step(
      "blocks: face unlock + catalog + aquarium GUI purchase",
      async () => {
        const win = await faceUnlock("blocks");
        const missing = await checkCatalog("blocks", win, bot1);
        if (missing.length > 0) {
          throw new Error(`blocks catalog missing SKUs: ${missing.join(", ")}`);
        }
        const record = await guiBuy({
          caseId: "blocks-fishing-aquarium-gui",
          traderId: "blocks",
          skuKey: "EQ:fugu-fishing:aquarium",
          bot: bot1,
          win,
          displayName: "ガラス水槽キット",
          material: "light_blue_stained_glass",
          priceMinor: 500_000,
          itemName: "light_blue_stained_glass",
          pdcChecks: [
            { key: "fugu_fishing:kit_kind", expect: (r) => r.includes("aquarium") },
            { key: "fugu:trader_equipment", expect: (r) => r.includes("EQ:fugu-fishing:aquarium") },
          ],
        });
        if (!record.pass) throw new Error(`aquarium case failed: ${record.detail}`);
        return `blocks unlocked; catalog SKUs=${expectedCatalog.filter((r) => r.traderId === "blocks").length} OK; aquarium claimed`;
      },
      240_000
    );

    await ctx.step(
      "blocks: /lounge buy billiards two-step + claim",
      async () => {
        const record = await twoStepPurchase({
          caseId: "blocks-lounge-billiards",
          traderId: "blocks",
          skuKey: "EQ:fugu-lounge:billiards",
          bot: bot1,
          step1Cmd: "/lounge buy billiards",
          makeStep2Cmd: (quoteId) => `/lounge buy confirm ${quoteId}`,
          successPred: (t) => /決済完了/.test(t),
          itemName: "dark_oak_slab",
          expectedDebitMinor: 1_500_000,
          pdcChecks: [
            { key: "fugu_lounge:place_item", expect: (r) => r.includes("billiards") },
            { key: "fugu:trader_equipment", expect: (r) => r.includes("EQ:fugu-lounge:billiards") },
          ],
        });
        if (!record.pass) throw new Error(`billiards case failed: ${record.detail}`);
        return "billiards claimed with place_item=PDC";
      },
      240_000
    );

    await ctx.step(
      "blocks: /kabu board two-step purchases (FUGU identity + auto normalization)",
      async () => {
        const boardCheck = (size, instrument) => [
          { key: "fugumarket:board_item_size", expect: (r) => r.includes(size) },
          {
            key: "fugumarket:board_item_instrument",
            expect: instrument === ""
              ? (r) => /""|no elements|Found no/i.test(r)
              : (r) => r.includes(instrument),
          },
        ];
        const first = await twoStepPurchase({
          caseId: "blocks-market-board-1x1-fugu",
          traderId: "blocks",
          skuKey: "EQ:fugu-market:board_1x1",
          optionArg: "FUGU",
          bot: bot1,
          step1Cmd: "/kabu board buy 1x1 FUGU",
          makeStep2Cmd: (quoteId) => `/kabu board buy 1x1 FUGU confirm ${quoteId}`,
          successPred: (t) => /決済が確定しました/.test(t),
          itemName: "glow_item_frame",
          expectedDebitMinor: 100_000,
          pdcChecks: boardCheck("1x1", "FUGU"),
        });
        if (!first.pass) throw new Error(`board FUGU case failed: ${first.detail}`);
        const second = await twoStepPurchase({
          caseId: "blocks-market-board-1x1-auto",
          traderId: "blocks",
          skuKey: "EQ:fugu-market:board_1x1",
          optionArg: "",
          bot: bot1,
          step1Cmd: "/kabu board buy 1x1 auto",
          makeStep2Cmd: (quoteId) => `/kabu board buy 1x1 confirm ${quoteId}`,
          successPred: (t) => /決済が確定しました/.test(t),
          itemName: "glow_item_frame",
          expectedDebitMinor: 100_000,
          pdcChecks: boardCheck("1x1", ""),
        });
        if (!second.pass) throw new Error(`board auto case failed: ${second.detail}`);
        if (first.orderId && second.orderId && first.orderId === second.orderId) {
          throw new Error("board FUGU/auto resolved to the same order (instrument identity collapsed)");
        }
        return `boards claimed; distinct orders ${first.orderId} / ${second.orderId}, auto option_arg=""`;
      },
      300_000
    );

    // ---- potion (Lyla) ----
    await ctx.step(
      "potion: face unlock + catalog + alchemy furnace GUI purchase",
      async () => {
        await spawnTrader("potion");
        const win = await faceUnlock("potion");
        const missing = await checkCatalog("potion", win, bot1);
        if (missing.length > 0) throw new Error(`potion catalog missing SKUs: ${missing.join(", ")}`);
        const record = await guiBuy({
          caseId: "potion-alchemy-cauldron-gui",
          traderId: "potion",
          skuKey: "EQ:fugu-potions:alchemy_cauldron",
          bot: bot1,
          win,
          displayName: "禁断の錬金炉",
          material: "cauldron",
          priceMinor: 500_000,
          itemName: "cauldron",
          pdcChecks: [
            { key: "fugu_potions:alchemy_cauldron", expect: (r) => r.includes("1b") },
            { key: "fugu:trader_equipment", expect: (r) => r.includes("EQ:fugu-potions:alchemy_cauldron") },
          ],
        });
        if (!record.pass) throw new Error(`alchemy case failed: ${record.detail}`);
        return "potion unlocked; catalog 1 SKU OK; furnace claimed";
      },
      240_000
    );

    // ---- food (Marron) ----
    await ctx.step(
      "food: face unlock + catalog + cafe counter GUI purchase",
      async () => {
        await spawnTrader("food");
        const win = await faceUnlock("food");
        const missing = await checkCatalog("food", win, bot1);
        if (missing.length > 0) throw new Error(`food catalog missing SKUs: ${missing.join(", ")}`);
        const record = await guiBuy({
          caseId: "food-cafe-counter-gui",
          traderId: "food",
          skuKey: "EQ:fugu-cooking:cafe_counter",
          bot: bot1,
          win,
          displayName: "喫茶・スイーツ台",
          material: "paper",
          priceMinor: 40_000,
          itemName: "paper",
          pdcChecks: [
            { key: "fugu_cooking:utensil_id", expect: (r) => r.includes("cafe_counter") },
            { key: "fugu:trader_equipment", expect: (r) => r.includes("EQ:fugu-cooking:cafe_counter") },
          ],
        });
        if (!record.pass) throw new Error(`cafe_counter case failed: ${record.detail}`);
        return "food unlocked; catalog 5 SKUs OK; cafe_counter claimed";
      },
      240_000
    );

    // ---- weapons (Gardo): dummy cap plan A + placement + non-OP admin refusal ----
    await ctx.step(
      "weapons: face unlock + catalog + non-OP admin dummy refusal",
      async () => {
        await spawnTrader("weapons");
        const win = await faceUnlock("weapons");
        const missing = await checkCatalog("weapons", win, bot1);
        if (missing.length > 0) throw new Error(`weapons catalog missing SKUs: ${missing.join(", ")}`);
        const openWin = bot1.currentWindow || window;
        if (openWin) {
          try {
            await bot1.closeWindow(openWin);
          } catch {
            // ignore
          }
          window = null;
        }
        const record = newCase({ caseId: "weapons-admin-dummy-nonop-refused", traderId: "weapons", skuKey: "EQ:fugu-combat:training_dummy" });
        record.playerUuid = uuidCandidates(bot2)[0] || null;
        record.isOpBefore = opsEntryPresent(BOT2);
        const beforeItems = countItem(bot2, "armor_stand");
        const beforeBalance = await balanceMinor(bot2).catch(() => null);
        record.beforeBalance = beforeBalance;
        const reply = await chatCmd(bot2, `/combat admin dummy ${BOT2}`, (t) => /OPのみ|権限|できません|無料配布しました/.test(t), { timeoutMs: 15_000 });
        ctx.note(`non-OP admin dummy reply: ${reply.slice(0, 300)}`);
        await ctx.sleep(800);
        record.afterBalance = await balanceMinor(bot2).catch(() => beforeBalance);
        record.claimedItemVerified = false;
        record.outcomeCode = "UNACCEPTED_REJECTED";
        record.deliveryProofStatus = "UNACCEPTED_REJECTED";
        record.detail = `reply=${reply.slice(0, 200)} armor_stand ${beforeItems}->${countItem(bot2, "armor_stand")}`;
        record.pass =
          /OPのみ|権限|できません/.test(reply) &&
          countItem(bot2, "armor_stand") === beforeItems &&
          (beforeBalance == null || record.afterBalance === beforeBalance);
        finalizeCase(record, bot2);
        if (!record.pass) throw new Error(`non-OP admin refusal case failed: ${record.detail}`);
        return "weapons unlocked; catalog 1 SKU OK; non-OP admin dummy refused";
      },
      240_000
    );

    await ctx.step(
      "weapons: dummy two-step purchases x2 + owned-union cap rejection + place 2",
      async () => {
        const buyDummy = async (suffix) =>
          twoStepPurchase({
            caseId: `weapons-training-dummy-${suffix}`,
            traderId: "weapons",
            skuKey: "EQ:fugu-combat:training_dummy",
            bot: bot1,
            step1Cmd: "/combat dummy",
            makeStep2Cmd: (quoteId) => `/combat dummy confirm ${quoteId}`,
            successPred: (t) => /決済が確定しました/.test(t),
            itemName: "armor_stand",
            expectedDebitMinor: 50_000,
            pdcChecks: [
              { key: "fugucombat:training_dummy_item", expect: (r) => r.includes("1b") },
              { key: "fugu:trader_equipment", expect: (r) => r.includes("EQ:fugu-combat:training_dummy") },
            ],
          });
        const first = await buyDummy("buy1");
        if (!first.pass) throw new Error(`dummy buy1 failed: ${first.detail}`);
        const second = await buyDummy("buy2");
        if (!second.pass) throw new Error(`dummy buy2 failed: ${second.detail}`);
        const third = await twoStepPurchase({
          caseId: "weapons-training-dummy-cap-reject",
          traderId: "weapons",
          skuKey: "EQ:fugu-combat:training_dummy",
          bot: bot1,
          step1Cmd: "/combat dummy",
          makeStep2Cmd: (quoteId) => `/combat dummy confirm ${quoteId}`,
          successPred: (t) => /決済が確定しました/.test(t),
          itemName: "armor_stand",
          expectedDebitMinor: 50_000,
          expectStep1Reject: true,
        });
        if (!third.pass) throw new Error(`dummy cap case failed: ${third.detail}`);
        await placeHeldDummy(platform.x1 + 2, platform.y + 1, platform.z1 + 2);
        await placeHeldDummy(platform.x1 + 4, platform.y + 1, platform.z1 + 2);
        return `dummy owned x2 claimed, 3rd rejected (${third.detail.slice(0, 140)}), placed=${placedDummies}`;
      },
      360_000
    );

    await ctx.step(
      "sell protection: claimed billiards equipment refused at /shop sell",
      async () => {
        const unlockReply = await rcon(`fuguvillager unlock ${BOT1} blackmarket b238-live-test-fixture`);
        ctx.note(`unlock blackmarket -> ${unlockReply.slice(0, 200)}`);
        await rcon(`deop ${BOT1}`);
        const record = newCase({ caseId: "sell-protection-billiards", traderId: "blackmarket", skuKey: "EQ:fugu-lounge:billiards" });
        record.playerUuid = uuidCandidates(bot1)[0] || null;
        record.isOpBefore = opsEntryPresent(BOT1);
        record.beforeBalance = await balanceMinor(bot1);
        const beforeItems = countItem(bot1, "dark_oak_slab");
        if (beforeItems < 1) throw new Error("billiards item missing before sell-protection case");
        const winP = waitWindow(bot1, 20_000);
        winP.catch(() => {});
        const mark = historyOf(bot1).length;
        await gapWait(lastPluginCmdAt, bot1, PLUGIN_CMD_GAP_MS);
        bot1.chat("/shop sell");
        const sellWin = await winP;
        window = sellWin;
        await ctx.sleep(500);
        const slot = (() => {
          const slots = sellWin.slots || [];
          const bottomStart = Number.isFinite(sellWin.inventoryStart) ? sellWin.inventoryStart : Math.max(0, slots.length - 36);
          for (let i = bottomStart; i < slots.length; i += 1) {
            if (slots[i] && slots[i].name === "dark_oak_slab") return i;
          }
          return -1;
        })();
        if (slot < 0) {
          try {
            await bot1.closeWindow(sellWin);
          } catch {
            // ignore
          }
          throw new Error("billiards item not found in /shop sell bottom inventory");
        }
        await bot1.clickWindow(slot, 0, 0);
        const refusal = await until(
          "equipment sell refusal chat",
          () => historyOf(bot1).slice(mark).find((l) => /買い取れません|売却できません/.test(l)) || null,
          15_000,
          200
        );
        ctx.note(`sell refusal: ${refusal}`);
        await ctx.sleep(500);
        if (bot1.currentWindow) {
          try {
            await bot1.closeWindow(bot1.currentWindow);
          } catch {
            // ignore
          }
        }
        record.afterBalance = await balanceMinor(bot1);
        record.claimedItemVerified = false;
        record.outcomeCode = "SELL_PROTECTED_REFUSAL";
        record.deliveryProofStatus = "SELL_PROTECTED_REFUSAL";
        record.detail = `refusal=${refusal} dark_oak_slab ${beforeItems}->${countItem(bot1, "dark_oak_slab")}`;
        record.pass = countItem(bot1, "dark_oak_slab") === beforeItems && record.afterBalance === record.beforeBalance;
        finalizeCase(record, bot1);
        if (!record.pass) throw new Error(`sell protection case failed: ${record.detail}`);
        return `sell refused (${refusal}); item and balance unchanged`;
      },
      240_000
    );

    await ctx.step(
      "RCON admin dummy fixture grants bot2 (console path)",
      async () => {
        await rcon(`clear ${BOT2}`);
        await ctx.sleep(400);
        const reply = await rcon(`combat admin dummy ${BOT2}`);
        ctx.note(`admin dummy RCON -> ${reply.slice(0, 300)}`);
        await waitUntil("bot2 admin dummy in inventory", () => countItem(bot2, "armor_stand") >= 1, 12_000);
        await rcon(`clear ${BOT2}`);
        return `admin grant OK (${reply.slice(0, 160)})`;
      },
      120_000
    );

    await ctx.step(
      "cleanup and evidence finalize",
      async () => {
        try {
          if (window && bot1) await bot1.closeWindow(window);
        } catch (err) {
          ctx.note(`close: ${err.message}`);
        }
        await killVillagersNearPlatform();
        await rcon(`execute in minecraft:overworld run kill @e[tag=${DUMMY_TAG}]`);
        await rcon(`clear ${BOT1}`);
        await rcon(`clear ${BOT2}`);
        await rcon(`deop ${BOT1}`);
        await rcon(`deop ${BOT2}`);
        if (platform) {
          await rcon(
            `execute in minecraft:overworld run fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:air`
          );
        }
        if (forceload) {
          await rcon(`execute in minecraft:overworld run forceload remove ${forceload.x} ${forceload.z}`);
        }
        try {
          const scan = ctx.log.scanErrors();
          fuguViaCount = scan && Number.isFinite(scan.fuguOrViaCount) ? scan.fuguOrViaCount : null;
        } catch {
          fuguViaCount = null;
        }
        try {
          const logPath = process.env.FUGU_LOG;
          const offset = Number(process.env.FUGU_LOG_OFFSET || 0);
          if (logPath && fs.existsSync(logPath)) {
            const text = fs.readFileSync(logPath, "utf8").slice(offset);
            const names = sidecar && sidecar.stagedJarSha256s
              ? Object.keys(sidecar.stagedJarSha256s).map((jar) => jar.replace(/\.jar$/i, "").replace(/-\d.*$/, ""))
              : ["FuguCore", "FuguVillagerBridge", "FuguLounge", "FuguMarket", "FuguCombat", "FuguCooking", "FuguFishing", "FuguPotions", "FuguMinionBridge"];
            loadedPluginsVerified = names.every((name) => new RegExp(`Loading server plugin ${name}\\b|\\[${name}\\] Loading`).test(text));
          }
        } catch {
          loadedPluginsVerified = null;
        }
        for (const record of cases) {
          if (record.fuguViaCount == null) record.fuguViaCount = fuguViaCount;
          if (record.loadedPluginsVerified == null) record.loadedPluginsVerified = loadedPluginsVerified;
        }
        const outPath = writeCasesJson();
        const passed = cases.filter((c) => c.pass).length;
        if (fuguViaCount !== 0) {
          throw new Error(`fuguViaCount=${fuguViaCount} (expected 0)`);
        }
        return `cases ${passed}/${cases.length} catalog ${catalogChecks.filter((c) => c.pass).length}/${catalogChecks.length} casesJson=${outPath}`;
      },
      180_000
    );
  } finally {
    try {
      if (window && bot1) await bot1.closeWindow(window);
    } catch (err) {
      ctx.note(`finally close: ${err.message}`);
    }
    try {
      if (platform) {
        await rcon(
          `execute in minecraft:overworld positioned ${platform.x1 + 3} ${platform.y + 1} ${platform.z1 + 2} run kill @e[type=minecraft:villager,distance=..14]`
        );
        await rcon(`execute in minecraft:overworld run kill @e[tag=${DUMMY_TAG}]`);
      }
      if (bot1) await rcon(`clear ${BOT1}`);
      if (bot2) await rcon(`clear ${BOT2}`);
      if (bot1) await rcon(`deop ${BOT1}`).catch(() => "");
      if (bot2) await rcon(`deop ${BOT2}`).catch(() => "");
      if (forceload) {
        await rcon(`execute in minecraft:overworld run forceload remove ${forceload.x} ${forceload.z}`);
      }
    } catch (err) {
      ctx.note(`finally cleanup: ${err.message}`);
    }
    try {
      if (!fuguViaCount && fuguViaCount !== 0) {
        const scan = ctx.log.scanErrors();
        fuguViaCount = scan && Number.isFinite(scan.fuguOrViaCount) ? scan.fuguOrViaCount : null;
      }
    } catch {
      // evidence file still records null fuguViaCount
    }
    for (const record of cases) {
      if (record.fuguViaCount == null) record.fuguViaCount = fuguViaCount;
      if (record.loadedPluginsVerified == null) record.loadedPluginsVerified = loadedPluginsVerified;
    }
    try {
      const outPath = writeCasesJson();
      if (outPath) ctx.note(`b238 cases json: ${outPath}`);
    } catch (err) {
      ctx.note(`cases json write failed: ${err.message}`);
    }
  }
}
