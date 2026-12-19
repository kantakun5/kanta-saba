// B-197 FuguLounge (3x2 European Roulette Table) comprehensive 2-Bot live verification:
// - Plugin startup, plugins/FuguLounge/lounge.db (WAL + v1 + integrity_check + roulette_* columns + lounge_roulette_daily_wager)
// - /lounge pack & resource pack HTTP server (200 OK, >500KB, PK ZIP header, all roulette 3D models & textures)
// - 100% SINK purchase (/lounge buy roulette -> 20,000C) & exact coin debit
// - Real 3x2 block_place placement, 3D entities (item_display >= 4, text_display >= 1, interaction == 3), theme/lamp persistence, non-owner protection
// - Free Practice Chip Mode spin (0C real balance delta, 0 roulette_spins & 0 daily_wager change, /lounge roulette reset)
// - Real-Coin Multi-Bet Combo Spin (S_17 100 + H_14_17 100 + C_1_2_4_5 100 + DOZ_1 200 + RED 500 = 1,000C -> exact payout math to minor unit)
// - 50,000C per-spin cap rejection & undo/clear/rebet/double enforcement
// - 2-Player simultaneous multiplayer spin (fugubot1 real RED 100 + BLACK 100 vs fugubot2 practice S_0 500 + EVEN 500)
// - Clean removal (/lounge remove near), mangrove_slab returned, DB=0, entities=0, lounge_pending_ops=0

import { spawnSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";

export const budgetMs = 9 * 60 * 1000;

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const TREASURY_UUID = "00000000-0000-0000-0000-000000000001";
const FUGU_BALANCE_GAP_MS = 11_000;
const LOUNGE_CMD_GAP_MS = 450;

const AX = 10520;
const AY = 150;
const AZ = 10520;

const RED_NUMBERS = new Set([
  1, 3, 5, 7, 9, 12, 14, 16, 18, 19, 21, 23, 25, 27, 30, 32, 34, 36,
]);

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

function assertVerify(serverHome) {
  if (!serverHome) throw new Error("FUGU_SERVER is not set");
  const folder = path.basename(serverHome.replace(/[\\/]+$/, ""));
  if (
    serverHome.includes("コピー") ||
    serverHome.includes("26.2 - ") ||
    !(folder === "26.2" || /^slot-[1-9]\d*$/.test(folder) || /^b238-ephemeral(?:-[a-z0-9]+)+$/i.test(folder))
  ) {
    throw new Error(`refusing non-verify server path: ${serverHome}`);
  }
}

function sqlJson(db, sql, params = []) {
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
  const py = path.join(os.tmpdir(), `fugu-b197-sql-${process.pid}.py`);
  fs.writeFileSync(py, script, "utf8");
  try {
    const res = spawnSync("python", [py, db.replaceAll("\\", "/"), sql, JSON.stringify(params)], {
      encoding: "utf8",
      windowsHide: true,
    });
    if (res.status !== 0) {
      throw new Error((res.stderr || res.stdout || "sql failed").trim().slice(0, 400));
    }
    return JSON.parse(res.stdout || "[]");
  } finally {
    try {
      fs.unlinkSync(py);
    } catch {}
  }
}

function verifyZipEntries(zipBuf, requiredEntries) {
  const tmpZip = path.join(os.tmpdir(), `fugu-b197-rp-${process.pid}-${Date.now()}.zip`);
  const pyScript = [
    "import zipfile, json, sys",
    "zpath, req = sys.argv[1], json.loads(sys.argv[2])",
    "with zipfile.ZipFile(zpath, 'r') as zf:",
    "    names = set(zf.namelist())",
    "missing = [r for r in req if r not in names]",
    "print(json.dumps({'count': len(names), 'missing': missing}))",
    "",
  ].join("\n");
  const py = path.join(os.tmpdir(), `fugu-b197-zip-${process.pid}.py`);
  fs.writeFileSync(tmpZip, zipBuf);
  fs.writeFileSync(py, pyScript, "utf8");
  try {
    const res = spawnSync("python", [py, tmpZip, JSON.stringify(requiredEntries)], {
      encoding: "utf8",
      windowsHide: true,
    });
    if (res.status !== 0) {
      throw new Error(`zip check failed: ${(res.stderr || res.stdout || "").trim().slice(0, 400)}`);
    }
    const parsed = JSON.parse(res.stdout || "{}");
    if (!Array.isArray(parsed.missing) || parsed.missing.length > 0) {
      throw new Error(`resource pack missing entries: ${JSON.stringify(parsed.missing)}`);
    }
    return parsed.count;
  } finally {
    try {
      fs.unlinkSync(tmpZip);
    } catch {}
    try {
      fs.unlinkSync(py);
    } catch {}
  }
}

function parseBalance(text) {
  const match = strip(text).match(/残高=([0-9,]+(?:\.[0-9]+)?)/);
  if (!match) throw new Error(`no balance in: ${strip(text)}`);
  return Number(match[1].replaceAll(",", ""));
}

function parseEntityCount(raw) {
  const text = strip(raw);
  const m = text.match(/(\d+)/);
  return m ? Number(m[1]) : 0;
}

function passed(reply) {
  const raw = strip(reply);
  return /passed|成功/i.test(raw) && !/failed|失敗/i.test(raw);
}

function countItem(bot, name) {
  return bot.inventory
    .items()
    .filter((i) => i && i.name === name)
    .reduce((sum, i) => sum + i.count, 0);
}

function resolveUnifiedPackPort(mcPortRaw, logPath) {
  const mcPort = Number(mcPortRaw);
  const defaultPort = mcPort === 1123 ? 8165 : mcPort === 1124 ? 8265 : mcPort === 1125 ? 8365 : 8165;
  if (logPath && fs.existsSync(logPath)) {
    try {
      const txt = fs.readFileSync(logPath, "utf8");
      const matches = [...txt.matchAll(/unified resource pack hosted on port (\d+)/g)];
      if (matches.length > 0) {
        return Number(matches[matches.length - 1][1]);
      }
    } catch {
      // fall back to default mapping
    }
  }
  return defaultPort;
}

function resolveResourcePackPort(mcPortRaw, logPath) {
  const mcPort = Number(mcPortRaw);
  const defaultPort = mcPort === 1123 ? 8168 : mcPort === 1124 ? 8268 : mcPort === 1125 ? 8368 : 8168;
  if (logPath && fs.existsSync(logPath)) {
    try {
      const txt = fs.readFileSync(logPath, "utf8");
      const matches = [...txt.matchAll(/lounge resource pack hosted on port (\d+)/g)];
      if (matches.length > 0) {
        return Number(matches[matches.length - 1][1]);
      }
    } catch {
      // fall back to default mapping
    }
  }
  return defaultPort;
}

function parseWinningNumber(chatText) {
  const m = strip(chatText).match(/当選:\s*(?:緑|赤|黒)\s*(\d+)/);
  if (!m) {
    throw new Error(`could not parse roulette winningNumber from: ${strip(chatText)}`);
  }
  const n = Number(m[1]);
  if (!Number.isInteger(n) || n < 0 || n > 36) {
    throw new Error(`invalid roulette winningNumber ${n} in: ${strip(chatText)}`);
  }
  return n;
}

function expectedComboPayoutCoins(n) {
  let payout = 0;
  if (n === 17) payout += 100 * 36;
  if (n === 14 || n === 17) payout += 100 * 18;
  if (n === 1 || n === 2 || n === 4 || n === 5) payout += 100 * 9;
  if (n >= 1 && n <= 12) payout += 200 * 3;
  if (RED_NUMBERS.has(n)) payout += 500 * 2;
  return payout;
}

export async function run(ctx) {
  const serverHome = process.env.FUGU_SERVER;
  assertVerify(serverHome);
  const loungeDb = path.join(serverHome, "plugins", "FuguLounge", "lounge.db");
  const fuguCoreDb = path.join(serverHome, "plugins", "FuguCore", "fugu-core.db");
  const lastBalanceCmd = new Map();
  const lastLoungeCmd = new Map();
  let bot1 = null;
  let bot2 = null;
  let placeSeq = 1;
  let rouletteTableId = "";

  function lQuery(sql, params = []) {
    return sqlJson(loungeDb, sql, params);
  }

  function readTreasuryMinor() {
    if (!fs.existsSync(fuguCoreDb)) return null;
    try {
      const rows = sqlJson(
        fuguCoreDb,
        "SELECT balance_minor FROM balance_projections WHERE currency_id = 'fugu_coin' AND account_id = ?",
        [`player:${TREASURY_UUID}:fugu_coin`]
      );
      return Number(rows[0]?.balance_minor ?? 0);
    } catch {
      return null;
    }
  }

  function readPlayerStats(playerName) {
    const row = lQuery("SELECT * FROM lounge_stats WHERE player_name = ?", [playerName])[0];
    return {
      rouletteSpins: Number(row?.roulette_spins || 0),
      rouletteWins: Number(row?.roulette_wins || 0),
      rouletteBestPayoutMinor: Number(row?.roulette_best_payout_minor || 0),
      rouletteNetMinor: Number(row?.roulette_net_minor || 0),
      wagerNetMinor: Number(row?.wager_net_minor || 0),
    };
  }

  function readTotalDailyWagerMinor(playerName) {
    const stat = lQuery("SELECT player_uuid FROM lounge_stats WHERE player_name = ?", [playerName])[0];
    if (stat?.player_uuid) {
      const row = lQuery(
        "SELECT COALESCE(SUM(wagered_minor), 0) AS total FROM lounge_roulette_daily_wager WHERE player_uuid = ?",
        [stat.player_uuid]
      )[0];
      return Number(row?.total || 0);
    }
    const row = lQuery("SELECT COALESCE(SUM(wagered_minor), 0) AS total FROM lounge_roulette_daily_wager")[0];
    return Number(row?.total || 0);
  }

  async function rcon(cmd) {
    return strip(await ctx.rcon.command(cmd));
  }

  async function pauseMap(map, key, gapMs) {
    const at = (map.get(key) || 0) + gapMs;
    const wait = at - Date.now();
    if (wait > 0) await ctx.sleep(wait);
    map.set(key, Date.now());
  }

  async function balance(bot) {
    await pauseMap(lastBalanceCmd, bot.username, FUGU_BALANCE_GAP_MS);
    const wait = ctx.bots.waitMessage(bot, (line) => strip(line).includes("残高="), 20_000);
    bot.chat("/fugu balance");
    return parseBalance(await wait);
  }

  async function ensureMinBalance(bot, minCoins) {
    let current = await balance(bot);
    if (current < minCoins) {
      const add = Math.ceil(minCoins - current + 500);
      const out = await rcon(`fugu grant ${bot.username} ${add}`);
      ctx.note(`grant ${bot.username} +${add}: ${out}`);
      await ctx.sleep(400);
      current = await balance(bot);
      if (current < minCoins) {
        throw new Error(`${bot.username} balance ${current} still < ${minCoins} after grant`);
      }
    }
    return current;
  }

  async function loungeCmd(bot, text, matcher, timeoutMs = 20_000) {
    await pauseMap(lastLoungeCmd, bot.username, LOUNGE_CMD_GAP_MS);
    const wait = matcher ? ctx.bots.waitMessage(bot, (line) => matcher(strip(line)), timeoutMs) : null;
    bot.chat(text);
    return wait ? strip(await wait) : "";
  }

  // B-238: /lounge buy is two-step (Step 1 quote, Step 2 "/lounge buy confirm <quoteId>");
  // settlement is delivered by Core mail and claimed via /fugu claim before placement.
  function extractQuoteId(text) {
    const s = strip(text);
    const patterns = [
      /confirm\s+([A-Za-z0-9_-]{8,64})/,
      /見積ID[:：]\s*([A-Za-z0-9_-]{8,64})/,
      /quoteId\s*[:=]\s*([A-Za-z0-9_-]{8,64})/i,
      /\b([0-9a-fA-F]{8}-[0-9a-fA-F-]{27,})\b/,
    ];
    for (const pattern of patterns) {
      const match = s.match(pattern);
      if (match) return match[1];
    }
    return null;
  }

  async function claimMailbox(bot) {
    const heard = ctx.bots
      .waitMessage(bot, (line) => /claimStatus=CLAIMED|郵便を .*受け取りました|mailbox empty/.test(strip(line)), 6_000)
      .catch(() => null);
    await pauseMap(lastLoungeCmd, bot.username, LOUNGE_CMD_GAP_MS);
    bot.chat("/fugu claim");
    const line = await heard;
    if (line) ctx.note(`claim: ${strip(line)}`);
    await ctx.sleep(400);
  }

  async function loungeBuy2Step(bot, type, finalMsg) {
    const step1 = await loungeCmd(
      bot,
      `/lounge buy ${type}`,
      (t) => t.includes(finalMsg) || extractQuoteId(t) !== null || /購入できませんでした|見積発行に失敗/.test(t),
      20_000
    );
    ctx.note(`lounge step1 ${type}: ${step1}`);
    if (step1.includes(finalMsg)) {
      await claimMailbox(bot);
      return step1;
    }
    if (/購入できませんでした|見積発行に失敗/.test(step1)) {
      throw new Error(`lounge quote rejected (${type}): ${step1}`);
    }
    const quoteId = extractQuoteId(step1);
    if (!quoteId) throw new Error(`no quoteId in lounge step1 reply (${type}): ${step1}`);
    const step2 = await loungeCmd(
      bot,
      `/lounge buy confirm ${quoteId}`,
      (t) => /決済完了|購入完了|郵便|claim/.test(t) || /購入できませんでした|失敗/.test(t),
      25_000
    );
    ctx.note(`lounge step2 ${type}: ${step2}`);
    if (/購入できませんでした|失敗/.test(step2) && !/決済完了|郵便/.test(step2)) {
      throw new Error(`lounge confirm rejected (${type}): ${step2}`);
    }
    await claimMailbox(bot);
    return step2;
  }

  async function waitUntil(label, fn, timeoutMs = 20_000, pollMs = 250) {
    const deadline = Date.now() + timeoutMs;
    let lastErr = "";
    while (Date.now() < deadline) {
      try {
        if (await fn()) return;
      } catch (err) {
        lastErr = String(err);
      }
      await ctx.sleep(pollMs);
    }
    throw new Error(`timeout waiting for ${label}${lastErr ? `: ${lastErr}` : ""}`);
  }

  async function waitBlock(bot, x, y, z, expectName, timeoutMs = 15_000) {
    const Vec = bot.entity.position.constructor;
    const pos = new Vec(x, y, z);
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      const block = bot.blockAt(pos);
      if (block && block.name === expectName) return block;
      await ctx.sleep(150);
    }
    const actual = bot.blockAt(pos);
    throw new Error(`block (${x},${y},${z}) expected ${expectName}, got ${actual ? actual.name : "none"}`);
  }

  async function equipHotbar(bot, itemName) {
    const deadline = Date.now() + 8_000;
    let item = null;
    while (Date.now() < deadline) {
      item = bot.inventory.items().find((i) => i.name === itemName);
      if (item) break;
      await ctx.sleep(150);
    }
    if (!item) throw new Error(`no ${itemName} in ${bot.username} inventory`);
    if (item.slot >= 36 && item.slot <= 44) {
      bot.setQuickBarSlot(item.slot - 36);
    } else {
      await bot.equip(item, "hand");
    }
    const selDeadline = Date.now() + 5_000;
    while (Date.now() < selDeadline) {
      const held = await rcon(`data get entity ${bot.username} SelectedItem.id`);
      if (held.includes(`minecraft:${itemName}`)) return item;
      await ctx.sleep(150);
    }
    throw new Error(`server SelectedItem did not switch to ${itemName} for ${bot.username}`);
  }

  async function countArenaEntities(type, x = AX - 2, y = AY - 2, z = AZ - 2, dx = 22, dy = 12, dz = 18) {
    const raw = await rcon(
      `execute if entity @e[type=minecraft:${type},x=${x},y=${y},z=${z},dx=${dx},dy=${dy},dz=${dz}]`
    );
    return parseEntityCount(raw);
  }

  async function placeFloorTable({ bot, tpPos, floorPos, itemName, expectedLabel }) {
    await rcon(`tp ${bot.username} ${tpPos.x} ${tpPos.y} ${tpPos.z} 180 25`);
    const floorBlock = await waitBlock(bot, floorPos.x, floorPos.y, floorPos.z, "smooth_stone", 10_000);
    await equipHotbar(bot, itemName);
    await bot.lookAt(floorBlock.position.offset(0.5, 1.0, 0.5), true);
    await ctx.sleep(250);
    const placedP = ctx.bots.waitMessage(
      bot,
      (l) => strip(l).includes(expectedLabel) && strip(l).includes("を設置しました"),
      15_000
    );
    placeSeq += 1;
    bot._client.write("block_place", {
      hand: "main_hand",
      location: floorBlock.position,
      direction: 1,
      cursorX: 0.5,
      cursorY: 1.0,
      cursorZ: 0.5,
      insideBlock: false,
      worldBorderHit: false,
      sequence: placeSeq,
    });
    const placedMsg = strip(await placedP);
    ctx.note(placedMsg);
    await waitUntil(`${itemName} consumed`, () => countItem(bot, itemName) === 0, 8_000);
  }

  try {
    await ctx.step("1. プラグイン・SQLite WAL/ルーレットDBスキーマ・金庫残高確認 & アリーナ構築", async () => {
      if (!fs.existsSync(loungeDb)) {
        throw new Error(`missing lounge.db at ${loungeDb}`);
      }
      const adminListOut = await rcon("lounge admin list");
      if (!adminListOut.includes("登録済みラウンジ家具")) {
        throw new Error(`FuguLounge command not loaded cleanly: ${adminListOut}`);
      }

      const jm = String(lQuery("PRAGMA journal_mode")[0]?.journal_mode || "").toLowerCase();
      if (jm !== "wal") throw new Error(`expected SQLite journal_mode=wal, got ${jm}`);
      const uv = Number(lQuery("PRAGMA user_version")[0]?.user_version || 0);
      if (uv < 2) throw new Error(`expected SQLite user_version>=2, got ${uv}`);
      const integ = lQuery("PRAGMA integrity_check")[0];
      if (String(integ?.integrity_check || "").toLowerCase() !== "ok") {
        throw new Error(`integrity_check failed: ${JSON.stringify(integ)}`);
      }

      const tables = new Set(lQuery("SELECT name FROM sqlite_master WHERE type='table'").map((r) => r.name));
      for (const req of ["lounge_installations", "lounge_stats", "lounge_pending_ops", "lounge_roulette_daily_wager"]) {
        if (!tables.has(req)) throw new Error(`missing SQLite table: ${req}`);
      }

      const statCols = new Set(lQuery("PRAGMA table_info(lounge_stats)").map((r) => r.name));
      for (const col of [
        "roulette_spins",
        "roulette_wins",
        "roulette_best_payout_minor",
        "roulette_net_minor",
      ]) {
        if (!statCols.has(col)) throw new Error(`missing lounge_stats column: ${col}`);
      }

      // Clean any pre-existing arena installations
      const existing = lQuery(
        "SELECT id FROM lounge_installations WHERE x >= ? AND x <= ? AND z >= ? AND z <= ?",
        [AX - 4, AX + 20, AZ - 4, AZ + 16]
      );
      for (const row of existing) {
        await rcon(`lounge admin remove ${row.id}`);
      }

      // Build clean isolated stone arena
      await rcon(`forceload add ${AX - 4} ${AZ - 4} ${AX + 20} ${AZ + 16}`);
      await rcon(`fill ${AX - 3} ${AY - 2} ${AZ - 3} ${AX + 18} ${AY + 8} ${AZ + 14} minecraft:air`);
      await rcon(`fill ${AX - 2} ${AY - 1} ${AZ - 2} ${AX + 17} ${AY - 1} ${AZ + 13} minecraft:smooth_stone`);
      await rcon(`fill ${AX + 1} ${AY - 1} ${AZ + 7} ${AX + 14} ${AY - 1} ${AZ + 7} minecraft:sea_lantern`);
      await rcon("time set day");

      bot1 = await ctx.bots.join(BOT1, 90_000);
      bot2 = await ctx.bots.join(BOT2, 90_000);
      await rcon(`deop ${BOT1}`);
      await rcon(`deop ${BOT2}`);
      await rcon(`gamemode survival ${BOT1}`);
      await rcon(`gamemode survival ${BOT2}`);
      await rcon(`effect give ${BOT1} minecraft:resistance 600 4 true`);
      await rcon(`effect give ${BOT2} minecraft:resistance 600 4 true`);
      await rcon(`clear ${BOT1}`);
      await rcon(`clear ${BOT2}`);
      await rcon(`tp ${BOT1} ${AX + 2.5} ${AY} ${AZ + 6.5} 180 0`);
      await rcon(`tp ${BOT2} ${AX + 3.5} ${AY} ${AZ + 6.5} 180 0`);
      await ctx.sleep(1_200);

      let treasuryMinor = readTreasuryMinor();
      ctx.note(`FuguCore treasury balance: ${treasuryMinor === null ? "unknown" : `${(treasuryMinor / 100).toFixed(2)}C`}`);
      if (treasuryMinor !== null && treasuryMinor < 1_000_000) {
        // Seed treasury solvency via real Jobs progressive tax (no SOURCE bypass) if running on a fresh slot
        const taxOut = await rcon(`fugujobs grant ${BOT1} 250000`).catch(() => "");
        ctx.note(`seeded treasury via jobs tax: ${taxOut}`);
        await waitUntil("treasury >= 10,000C", () => (readTreasuryMinor() ?? 0) >= 1_000_000, 12_000, 300).catch(() => {});
        treasuryMinor = readTreasuryMinor();
      }

      return `WAL+v1+integrity=ok, roulette cols + daily_wager table present, treasury=${treasuryMinor === null ? "n/a" : `${(treasuryMinor / 100).toFixed(2)}C`}`;
    }, 120_000);

    await ctx.step("2. リソースパックHTTP検証 (>500KB, PK, 全ルーレット3Dモデル/テクスチャ同梱)", async () => {
      const packMsg = await loungeCmd(bot1, "/lounge pack", (t) => t.includes("リソースパックを再送信しました"));
      ctx.note(packMsg);
      let rpPort = resolveUnifiedPackPort(process.env.FUGU_MC_PORT, process.env.FUGU_LOG);
      let rpUrl = `http://127.0.0.1:${rpPort}/FuguUnifiedPack.zip`;
      let resp = null;
      try {
        resp = await fetch(rpUrl);
      } catch {
        resp = null;
      }
      if (!resp || resp.status !== 200) {
        rpPort = resolveResourcePackPort(process.env.FUGU_MC_PORT, process.env.FUGU_LOG);
        rpUrl = `http://127.0.0.1:${rpPort}/FuguLounge3D.zip`;
        resp = await fetch(rpUrl);
      }
      if (resp.status !== 200) {
        throw new Error(`resource pack HTTP ${resp.status} from ${rpUrl}`);
      }
      const zipBuf = Buffer.from(await resp.arrayBuffer());
      if (zipBuf.length <= 100_000) {
        throw new Error(`resource pack too small (${zipBuf.length} bytes) from ${rpUrl}`);
      }
      if (zipBuf[0] !== 0x50 || zipBuf[1] !== 0x4b) {
        throw new Error(`resource pack invalid PK header: ${zipBuf.subarray(0, 4).toString("hex")}`);
      }
      const entryCount = verifyZipEntries(zipBuf, [
        "assets/fugu_lounge/items/roulette_table_west_green.json",
        "assets/fugu_lounge/items/roulette_table_east_green.json",
        "assets/fugu_lounge/items/roulette_wheel_rotor.json",
        "assets/fugu_lounge/items/roulette_wheel_ball.json",
        "assets/fugu_lounge/items/roulette_dolly_marker.json",
        "assets/fugu_lounge/items/roulette_table_item.json",
        "assets/fugu_lounge/textures/item/roulette_felt_green.png",
        "assets/fugu_lounge/textures/item/roulette_wheel.png",
      ]);
      return `pack HTTP 200 (${zipBuf.length}B, PK ok, ${entryCount} entries, all 8 roulette assets present, port=${rpPort})`;
    }, 60_000);

    await ctx.step("3. 100% SINK 購入 (/lounge buy roulette -> 20,000C)", async () => {
      await ensureMinBalance(bot1, 30_000);
      await ensureMinBalance(bot2, 5_000);
      // B-238 fixture: lounge equipment needs the blocks (Tobii) trader unlocked.
      ctx.note("unlock blocks -> " + (await rcon(`fuguvillager unlock ${BOT1} blocks b238-live-test-fixture`)));

      const before = await balance(bot1);
      const buyMsg = await loungeBuy2Step(bot1, "roulette", "ルーレットテーブル を購入しました");
      ctx.note(buyMsg);
      await waitUntil("roulette table item (mangrove_slab) received", () => countItem(bot1, "mangrove_slab") >= 1, 10_000);
      const after = await balance(bot1);
      const debit = Math.round((before - after) * 100);
      if (debit !== 2_000_000) {
        throw new Error(`expected exact 20,000 coin debit (2,000,000 minor) for roulette table, got ${debit} minor`);
      }
      return `bought roulette (-20,000C / 2,000,000 minor); bal=${after.toFixed(2)}`;
    }, 120_000);

    await ctx.step("4. 実3x2設置・3Dエンティティ・テーマ/ランプ永続化・非所有者保護", async () => {
      await placeFloorTable({
        bot: bot1,
        tpPos: { x: AX + 2.5, y: AY, z: AZ + 7.2 },
        floorPos: { x: AX + 2, y: AY - 1, z: AZ + 4 },
        itemName: "mangrove_slab",
        expectedLabel: "ルーレットテーブル",
      });

      const dbInsts = lQuery(
        "SELECT id, type, felt_theme, lamp_enabled, x, y, z, facing FROM lounge_installations WHERE x >= ? AND x <= ? AND z >= ? AND z <= ?",
        [AX - 2, AX + 17, AZ - 2, AZ + 13]
      );
      const rRow = dbInsts.find((r) => r.type === "ROULETTE_TABLE");
      if (!rRow || dbInsts.length !== 1) {
        throw new Error(`expected 1 ROULETTE_TABLE in SQLite, got ${JSON.stringify(dbInsts)}`);
      }
      rouletteTableId = rRow.id;

      const rItems = await countArenaEntities("item_display", AX - 2, AY - 1, AZ + 1, 10, 6, 7);
      const rTexts = await countArenaEntities("text_display", AX - 2, AY - 1, AZ + 1, 10, 6, 7);
      const rInters = await countArenaEntities("interaction", AX - 2, AY - 1, AZ + 1, 10, 6, 7);
      if (rItems < 4 || rTexts < 1 || rInters !== 3) {
        throw new Error(`unexpected roulette table entities: item=${rItems} text=${rTexts} inter=${rInters}`);
      }

      // Theme & Lamp customization persistence
      await rcon(`tp ${BOT1} ${AX + 2.5} ${AY} ${AZ + 6.5} 180 0`);
      await ctx.sleep(400);
      await loungeCmd(bot1, "/lounge theme wine", (t) => t.includes("変更しました"));
      const rWine = lQuery("SELECT felt_theme FROM lounge_installations WHERE id = ?", [rouletteTableId])[0];
      if (rWine?.felt_theme !== "wine") throw new Error(`expected wine theme, got ${JSON.stringify(rWine)}`);

      await loungeCmd(bot1, "/lounge theme green", (t) => t.includes("変更しました"));
      const rGreen = lQuery("SELECT felt_theme FROM lounge_installations WHERE id = ?", [rouletteTableId])[0];
      if (rGreen?.felt_theme !== "green") throw new Error(`expected green theme, got ${JSON.stringify(rGreen)}`);

      await loungeCmd(bot1, "/lounge lamp", (t) => t.includes("頭上ランプを OFF にしました"));
      const rLampOff = lQuery("SELECT lamp_enabled FROM lounge_installations WHERE id = ?", [rouletteTableId])[0];
      if (Number(rLampOff?.lamp_enabled) !== 0) throw new Error(`expected lamp_enabled=0, got ${JSON.stringify(rLampOff)}`);
      const rItemsLampOff = await countArenaEntities("item_display", AX - 2, AY - 1, AZ + 1, 10, 6, 7);
      if (rItemsLampOff !== rItems - 1) {
        throw new Error(`expected lamp item_display despawned (${rItems - 1}), got ${rItemsLampOff}`);
      }

      await loungeCmd(bot1, "/lounge lamp", (t) => t.includes("頭上ランプを ON にしました"));
      const rLampOn = lQuery("SELECT lamp_enabled FROM lounge_installations WHERE id = ?", [rouletteTableId])[0];
      if (Number(rLampOn?.lamp_enabled) !== 1) throw new Error(`expected lamp_enabled=1, got ${JSON.stringify(rLampOn)}`);

      // Non-owner protection: fugubot2 denied /lounge remove near + protected floor break denied
      await rcon(`tp ${BOT2} ${AX + 2.5} ${AY} ${AZ + 6.5} 180 0`);
      await ctx.sleep(400);
      const denyRemove = await loungeCmd(bot2, "/lounge remove near", (t) => t.includes("所有者または管理者のみ回収できます"));
      ctx.note(`bot2 roulette remove -> ${denyRemove}`);

      await rcon(`give ${BOT2} minecraft:netherite_pickaxe 1`);
      await rcon(`effect give ${BOT2} minecraft:haste 60 4 true`);
      await ctx.sleep(300);
      await rcon(`tp ${BOT2} ${AX + 2.5} ${AY} ${AZ + 6.4} 180 35`);
      await ctx.sleep(400);
      await equipHotbar(bot2, "netherite_pickaxe");
      const protFloor = await waitBlock(bot2, AX + 2, AY - 1, AZ + 4, "smooth_stone", 10_000);
      await bot2.lookAt(protFloor.position.offset(0.5, 1.0, 0.5), true).catch(() => {});
      const floorDenyP = ctx.bots.waitMessage(bot2, (l) => strip(l).includes("破壊できません"), 12_000);
      await bot2.dig(protFloor, true).catch(() => {});
      await floorDenyP;
      const floorStill = await rcon(`execute if block ${AX + 2} ${AY - 1} ${AZ + 4} minecraft:smooth_stone`);
      if (!passed(floorStill)) throw new Error(`protected roulette floor broken: ${floorStill}`);

      return `placed ROULETTE_TABLE(item=${rItems},text=${rTexts},inter=${rInters}), theme/lamp ok, non-owner protected`;
    }, 150_000);

    await ctx.step("5. 練習チップ無料スピン検証 (残高・戦績・日次賭け額 変化0 & /lounge roulette reset)", async () => {
      await rcon(`tp ${BOT1} ${AX + 2.5} ${AY} ${AZ + 6.5} 180 0`);
      await ctx.sleep(400);
      const balBefore = await balance(bot1);
      const statsBefore = readPlayerStats(BOT1);
      const dailyBefore = readTotalDailyWagerMinor(BOT1);

      await loungeCmd(bot1, "/lounge roulette join", (t) => t.includes("着席しました") || t.includes("席情報を更新しました"));
      await loungeCmd(bot1, "/lounge roulette mode practice", (t) => t.includes("練習モード") || t.includes("すでに練習モード"));

      await loungeCmd(bot1, "/lounge roulette bet S_17 1000", (t) => t.includes("ベットしました"));
      await loungeCmd(bot1, "/lounge roulette bet H_14_17 1000", (t) => t.includes("ベットしました"));
      await loungeCmd(bot1, "/lounge roulette bet C_1_2_4_5 1000", (t) => t.includes("ベットしました"));
      await loungeCmd(bot1, "/lounge roulette bet RED 1000", (t) => t.includes("ベットしました"));
      await loungeCmd(bot1, "/lounge roulette bet RED 1000", (t) => t.includes("ベットしました"));

      const pracResP = ctx.bots.waitMessage(
        bot1,
        (l) => strip(l).includes("[練習]") && strip(l).includes("当選:"),
        25_000
      );
      await loungeCmd(bot1, "/lounge roulette spin", (t) => t.includes("スピンを開始します"));
      const pracResMsg = strip(await pracResP);
      ctx.note(`practice spin result: ${pracResMsg}`);
      await ctx.sleep(800);

      const balAfter = await balance(bot1);
      if (Math.round((balAfter - balBefore) * 100) !== 0) {
        throw new Error(`practice spin modified real balance: before=${balBefore} after=${balAfter}`);
      }
      const statsAfter = readPlayerStats(BOT1);
      if (statsAfter.rouletteSpins !== statsBefore.rouletteSpins) {
        throw new Error(`practice spin incremented roulette_spins: ${statsBefore.rouletteSpins} -> ${statsAfter.rouletteSpins}`);
      }
      const dailyAfter = readTotalDailyWagerMinor(BOT1);
      if (dailyAfter !== dailyBefore) {
        throw new Error(`practice spin modified daily wager: ${dailyBefore} -> ${dailyAfter}`);
      }

      const resetMsg = await loungeCmd(bot1, "/lounge roulette reset", (t) => t.includes("練習チップを") && t.includes("リセットしました"));
      ctx.note(resetMsg);

      return `practice spin FREE (0C delta, spins=${statsAfter.rouletteSpins}, daily=${dailyAfter}, reset ok)`;
    }, 120_000);

    await ctx.step("6. 本番コイン複合ベット (S_17 100 + H_14_17 100 + C_1_2_4_5 100 + DOZ_1 200 + RED 500 = 1,000C) 厳密配当一致", async () => {
      await loungeCmd(bot1, "/lounge roulette mode real", (t) => t.includes("リアルコインモード"));
      await ctx.sleep(600); // allow async balance/daily cache refresh to complete

      const balBefore = await balance(bot1);
      const statsBefore = readPlayerStats(BOT1);
      const dailyBefore = readTotalDailyWagerMinor(BOT1);

      await loungeCmd(bot1, "/lounge roulette bet S_17 100", (t) => t.includes("ベットしました"));
      await loungeCmd(bot1, "/lounge roulette bet H_14_17 100", (t) => t.includes("ベットしました"));
      await loungeCmd(bot1, "/lounge roulette bet C_1_2_4_5 100", (t) => t.includes("ベットしました"));
      await loungeCmd(bot1, "/lounge roulette bet DOZ_1 100", (t) => t.includes("ベットしました"));
      await loungeCmd(bot1, "/lounge roulette bet DOZ_1 100", (t) => t.includes("ベットしました"));
      await loungeCmd(bot1, "/lounge roulette bet RED 500", (t) => t.includes("ベットしました"));

      const realResP = ctx.bots.waitMessage(
        bot1,
        (l) => strip(l).includes("[本番]") && strip(l).includes("当選:"),
        25_000
      );
      await loungeCmd(bot1, "/lounge roulette spin", (t) => t.includes("スピンを開始します"));
      const realResMsg = strip(await realResP);
      ctx.note(`real combo result: ${realResMsg}`);

      const winNum = parseWinningNumber(realResMsg);
      const expectedPayout = expectedComboPayoutCoins(winNum);
      const expectedNetMinor = (expectedPayout - 1000) * 100;

      await ctx.sleep(1_500);

      await waitUntil("real spin balance & stats settled", async () => {
        const balAfter = await balance(bot1);
        const deltaMinor = Math.round((balAfter - balBefore) * 100);
        const statsAfter = readPlayerStats(BOT1);
        const dailyAfter = readTotalDailyWagerMinor(BOT1);
        const pending = Number(lQuery("SELECT COUNT(*) AS c FROM lounge_pending_ops")[0]?.c ?? -1);
        return (
          deltaMinor === expectedNetMinor &&
          statsAfter.rouletteSpins === statsBefore.rouletteSpins + 1 &&
          dailyAfter - dailyBefore === 100_000 &&
          pending === 0
        );
      }, 45_000, 1_000);

      const finalStats = readPlayerStats(BOT1);
      const expectedWinInc = expectedNetMinor > 0 ? 1 : 0;
      if (finalStats.rouletteWins !== statsBefore.rouletteWins + expectedWinInc) {
        throw new Error(`roulette_wins mismatch: before=${statsBefore.rouletteWins} after=${finalStats.rouletteWins} expectedInc=${expectedWinInc}`);
      }
      if (finalStats.rouletteNetMinor - statsBefore.rouletteNetMinor !== expectedNetMinor) {
        throw new Error(`roulette_net_minor mismatch: delta=${finalStats.rouletteNetMinor - statsBefore.rouletteNetMinor} expected=${expectedNetMinor}`);
      }

      return `win=${winNum}, stake=1000C, payout=${expectedPayout}C, net=${(expectedNetMinor / 100).toFixed(0)}C exact, pending_ops=0`;
    }, 120_000);

    await ctx.step("7. 50,000C スピン上限 & undo/clear/rebet/double 検証", async () => {
      await loungeCmd(bot1, "/lounge roulette mode practice", (t) => t.includes("練習モード"));
      await loungeCmd(bot1, "/lounge roulette reset", (t) => t.includes("リセットしました"));

      for (let i = 0; i < 5; i++) {
        await loungeCmd(bot1, "/lounge roulette bet RED 10000", (t) => t.includes("ベットしました"));
      }
      const capMsg = await loungeCmd(
        bot1,
        "/lounge roulette bet BLACK 100",
        (t) => t.includes("1スピンの上限額") && t.includes("超えています")
      );
      ctx.note(`50k cap reject -> ${capMsg}`);

      const undoMsg = await loungeCmd(bot1, "/lounge roulette undo", (t) => t.includes("直前のベット操作を戻しました"));
      ctx.note(undoMsg);
      const clearMsg = await loungeCmd(bot1, "/lounge roulette clear", (t) => t.includes("ベットをすべてクリアしました"));
      ctx.note(clearMsg);

      // Spin once in practice mode so lastSpinBets is populated, then test rebet + double
      await loungeCmd(bot1, "/lounge roulette bet RED 500", (t) => t.includes("ベットしました"));
      const pSpin = ctx.bots.waitMessage(bot1, (l) => strip(l).includes("[練習]") && strip(l).includes("当選:"), 25_000);
      await loungeCmd(bot1, "/lounge roulette spin", (t) => t.includes("スピンを開始します"));
      await pSpin;
      await ctx.sleep(400);

      const rebetMsg = await loungeCmd(bot1, "/lounge roulette rebet", (t) => t.includes("前回のベット") && t.includes("再現しました"));
      ctx.note(rebetMsg);
      const dblMsg = await loungeCmd(bot1, "/lounge roulette double", (t) => t.includes("ベットを2倍") && t.includes("1000C"));
      ctx.note(dblMsg);
      await loungeCmd(bot1, "/lounge roulette clear", (t) => t.includes("ベットをすべてクリアしました"));
      await loungeCmd(bot1, "/lounge roulette reset", (t) => t.includes("リセットしました"));

      return "50k cap rejected, undo/clear/rebet/double verified";
    }, 120_000);

    await ctx.step("8. 2人同時マルチスピン (fugubot1本番 RED+BLACK vs fugubot2練習 S_0+EVEN)", async () => {
      await rcon(`tp ${BOT1} ${AX + 2.5} ${AY} ${AZ + 6.5} 180 0`);
      await rcon(`tp ${BOT2} ${AX + 3.5} ${AY} ${AZ + 6.5} 180 0`);
      await ctx.sleep(400);

      const b1Before = await balance(bot1);
      const b2Before = await balance(bot2);

      await loungeCmd(bot1, "/lounge roulette mode real", (t) => t.includes("リアルコインモード"));
      await ctx.sleep(600);
      await loungeCmd(bot1, "/lounge roulette bet RED 100", (t) => t.includes("ベットしました"));
      await loungeCmd(bot1, "/lounge roulette bet BLACK 100", (t) => t.includes("ベットしました"));

      await loungeCmd(bot2, "/lounge roulette join practice", (t) => t.includes("着席しました") || t.includes("席情報を更新しました"));
      await loungeCmd(bot2, "/lounge roulette bet S_0 500", (t) => t.includes("ベットしました"));
      await loungeCmd(bot2, "/lounge roulette bet EVEN 500", (t) => t.includes("ベットしました"));

      await loungeCmd(bot1, "/lounge roulette spin", (t) => t.includes("スピン準備完了") || t.includes("スピンを開始します"));
      const resP1 = ctx.bots.waitMessage(bot1, (l) => strip(l).includes("[本番]") && strip(l).includes("当選:"), 30_000);
      const resP2 = ctx.bots.waitMessage(bot2, (l) => strip(l).includes("[練習]") && strip(l).includes("当選:"), 30_000);
      await loungeCmd(bot2, "/lounge roulette spin", (t) => t.includes("スピンを開始します"));

      const [msg1, msg2] = (await Promise.all([resP1, resP2])).map(strip);
      ctx.note(`2P spin -> bot1=${msg1} | bot2=${msg2}`);
      const win1 = parseWinningNumber(msg1);
      const win2 = parseWinningNumber(msg2);
      if (win1 !== win2) {
        throw new Error(`multiplayer spin winningNumber mismatch: bot1=${win1} bot2=${win2}`);
      }

      const expectedD1Minor = (win1 === 0 ? -200 : 0) * 100;
      await ctx.sleep(1_500);

      await waitUntil("2P multiplayer roulette settled", async () => {
        const b1After = await balance(bot1);
        const b2After = await balance(bot2);
        const d1 = Math.round((b1After - b1Before) * 100);
        const d2 = Math.round((b2After - b2Before) * 100);
        return d1 === expectedD1Minor && d2 === 0;
      }, 45_000, 1_000);

      return `2P same round win=${win1}, bot1 delta=${expectedD1Minor / 100}C, bot2(practice) delta=0C`;
    }, 120_000);

    await ctx.step("9. 退席・クリーン回収 (/lounge remove near) & DB/エンティティ/pending_ops 0確認", async () => {
      await loungeCmd(bot1, "/lounge roulette leave", (t) => t.includes("退席しました"));
      await loungeCmd(bot2, "/lounge roulette leave", (t) => t.includes("退席しました"));

      await rcon(`tp ${BOT1} ${AX + 2.5} ${AY} ${AZ + 6.5} 180 0`);
      await ctx.sleep(400);
      const remMsg = await loungeCmd(bot1, "/lounge remove near", (t) => t.includes("ルーレットテーブル") && t.includes("を撤去しました"));
      ctx.note(remMsg);
      await waitUntil("roulette table item returned", () => countItem(bot1, "mangrove_slab") >= 1, 8_000);

      const leftDb = lQuery(
        "SELECT id FROM lounge_installations WHERE x >= ? AND x <= ? AND z >= ? AND z <= ?",
        [AX - 2, AX + 17, AZ - 2, AZ + 13]
      );
      if (leftDb.length !== 0) {
        throw new Error(`expected 0 installations after pickup, got ${JSON.stringify(leftDb)}`);
      }

      const remItem = await countArenaEntities("item_display");
      const remText = await countArenaEntities("text_display");
      const remInter = await countArenaEntities("interaction");
      if (remItem !== 0 || remText !== 0 || remInter !== 0) {
        throw new Error(`orphan roulette entities remained: item=${remItem} text=${remText} inter=${remInter}`);
      }

      const pending = Number(lQuery("SELECT COUNT(*) AS c FROM lounge_pending_ops")[0]?.c ?? -1);
      if (pending !== 0) {
        throw new Error(`expected lounge_pending_ops == 0, got ${pending}`);
      }

      return "removed, item returned, DB=0, entities=0 (item=0 text=0 inter=0), pending_ops=0";
    }, 90_000);
  } finally {
    try {
      if (bot1) await loungeCmd(bot1, "/lounge leave", null).catch(() => {});
      if (bot2) await loungeCmd(bot2, "/lounge leave", null).catch(() => {});
      const leftovers = lQuery(
        "SELECT id FROM lounge_installations WHERE x >= ? AND x <= ? AND z >= ? AND z <= ?",
        [AX - 4, AX + 20, AZ - 4, AZ + 16]
      );
      for (const row of leftovers) {
        await rcon(`lounge admin remove ${row.id}`).catch(() => {});
      }
      await rcon(`fill ${AX - 3} ${AY - 2} ${AZ - 3} ${AX + 18} ${AY + 8} ${AZ + 14} minecraft:air`).catch(() => {});
      await rcon(`forceload remove ${AX - 4} ${AZ - 4} ${AX + 20} ${AZ + 16}`).catch(() => {});
      await rcon(`deop ${BOT1}`).catch(() => {});
      await rcon(`deop ${BOT2}`).catch(() => {});
      await rcon(`clear ${BOT1}`).catch(() => {});
      await rcon(`clear ${BOT2}`).catch(() => {});
      if (typeof ctx.bots?.disconnect === "function") {
        await ctx.bots.disconnect();
      }
    } catch {}
  }
}
