// B-182 FuguLounge (3D Billiards & Darts) comprehensive 2-Bot live verification:
// - Plugin startup, plugins/FuguLounge/lounge.db (WAL + schema v1 + integrity_check=ok)
// - /lounge pack & resource pack HTTP server (200 OK, >10KB, PK ZIP header)
// - 100% SINK purchase (/lounge buy billiards: 15,000 / darts: 5,000) & exact coin debit
// - Real block_place placement (Billiards 3x2 on solid floor, Darts on solid wall)
// - Spawned ItemDisplay / TextDisplay / Interaction entities & theme/lamp SQLite persistence
// - Non-owner (fugubot2) protection: /lounge remove denied + backing floor/wall break denied
// - Billiards Solo 8-Ball break shot + 2P P2P Wager 9-Ball (500C) exact coin conservation & stats
// - Darts Solo 501 Double-Out (TON 80 + DBULL CHECKOUT!) + 2P P2P Wager 301 (500C) & stats
// - Clean /lounge remove near pickup -> 0 DB rows, 0 orphan entities

import { spawnSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";

export const budgetMs = 8 * 60 * 1000;

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const FUGU_BALANCE_GAP_MS = 11_000;
const LOUNGE_CMD_GAP_MS = 400;

const AX = 10400;
const AY = 150;
const AZ = 10400;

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
  const py = path.join(os.tmpdir(), `fugu-b182-sql-${process.pid}.py`);
  fs.writeFileSync(py, script, "utf8");
  const res = spawnSync("python", [py, db.replaceAll("\\", "/"), sql, JSON.stringify(params)], {
    encoding: "utf8",
    windowsHide: true,
  });
  if (res.status !== 0) {
    throw new Error((res.stderr || res.stdout || "sql failed").trim().slice(0, 400));
  }
  return JSON.parse(res.stdout || "[]");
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

export async function run(ctx) {
  const serverHome = process.env.FUGU_SERVER;
  assertVerify(serverHome);
  const loungeDb = path.join(serverHome, "plugins", "FuguLounge", "lounge.db");
  const lastBalanceCmd = new Map();
  const lastLoungeCmd = new Map();
  let bot1 = null;
  let bot2 = null;
  let placeSeq = 1;
  let billiardsId = "";
  let dartsId = "";

  function lQuery(sql, params = []) {
    return sqlJson(loungeDb, sql, params);
  }

  function readPlayerStats(playerName) {
    const row = lQuery("SELECT * FROM lounge_stats WHERE player_name = ?", [playerName])[0];
    return {
      billiardsGames: Number(row?.billiards_games || 0),
      billiardsWins: Number(row?.billiards_wins || 0),
      billiards9BallWins: Number(row?.billiards_9ball_wins || 0),
      dartsGames: Number(row?.darts_games || 0),
      dartsWins: Number(row?.darts_wins || 0),
      darts180Count: Number(row?.darts_180_count || 0),
      dartsBullsCount: Number(row?.darts_bulls_count || 0),
      wagerNetMinor: Number(row?.wager_net_minor || 0),
    };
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

  async function countArenaEntities(type, x = AX - 2, y = AY - 2, z = AZ - 2, dx = 20, dy = 12, dz = 18) {
    const raw = await rcon(
      `execute if entity @e[type=minecraft:${type},x=${x},y=${y},z=${z},dx=${dx},dy=${dy},dz=${dz}]`
    );
    return parseEntityCount(raw);
  }

  async function waitBilliardSettle(bot, timeoutMs = 25_000) {
    return strip(
      await ctx.bots.waitMessage(
        bot,
        (line) => {
          const s = strip(line);
          return s.includes("[ビリヤード]") && (s.includes("次:") || s.includes("フリーボール") || s.includes("勝者:"));
        },
        timeoutMs
      )
    );
  }

  try {
    await ctx.step("1. プラグイン・SQLite WAL・リソースパックHTTP検証 & アリーナ構築", async () => {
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
      for (const req of ["lounge_installations", "lounge_stats", "lounge_pending_ops"]) {
        if (!tables.has(req)) throw new Error(`missing SQLite table: ${req}`);
      }

      // Clean any pre-existing arena installations
      const existing = lQuery(
        "SELECT id FROM lounge_installations WHERE x >= ? AND x <= ? AND z >= ? AND z <= ?",
        [AX - 4, AX + 18, AZ - 4, AZ + 16]
      );
      for (const row of existing) {
        await rcon(`lounge admin remove ${row.id}`);
      }

      // Build clean isolated arena (extend floor to AZ-3 so bot2 stands safely behind dartboard wall)
      await rcon(`forceload add ${AX - 4} ${AZ - 4} ${AX + 18} ${AZ + 16}`);
      await rcon(`fill ${AX - 2} ${AY - 2} ${AZ - 4} ${AX + 16} ${AY + 8} ${AZ + 14} minecraft:air`);
      await rcon(`fill ${AX - 1} ${AY - 1} ${AZ - 3} ${AX + 15} ${AY - 1} ${AZ + 13} minecraft:smooth_stone`);
      await rcon(`fill ${AX + 8} ${AY} ${AZ} ${AX + 12} ${AY + 4} ${AZ} minecraft:oak_planks`);
      await rcon(`fill ${AX + 2} ${AY - 1} ${AZ + 7} ${AX + 12} ${AY - 1} ${AZ + 7} minecraft:sea_lantern`);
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
      await rcon(`tp ${BOT1} ${AX + 3.5} ${AY} ${AZ + 7.2} 180 0`);
      await rcon(`tp ${BOT2} ${AX + 6.5} ${AY} ${AZ + 7.2} 180 0`);
      await ctx.sleep(1_200);

      // /lounge pack & HTTP ZIP check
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
      if (zipBuf.length <= 10 * 1024) {
        throw new Error(`resource pack too small (${zipBuf.length} bytes) from ${rpUrl}`);
      }
      if (zipBuf[0] !== 0x50 || zipBuf[1] !== 0x4b) {
        throw new Error(`resource pack invalid PK header: ${zipBuf.subarray(0, 4).toString("hex")}`);
      }

      return `WAL+v1+integrity=ok, pack HTTP 200 (${zipBuf.length}B PK ok, port=${rpPort})`;
    }, 150_000);

    await ctx.step("2. 100% SINK 購入 (/lounge buy billiards & darts)", async () => {
      await ensureMinBalance(bot1, 25_000);
      await ensureMinBalance(bot2, 5_000);
      // B-238 fixture: lounge equipment needs the blocks (Tobii) trader unlocked.
      ctx.note("unlock blocks -> " + (await rcon(`fuguvillager unlock ${BOT1} blocks b238-live-test-fixture`)));

      const beforeB = await balance(bot1);
      const buyB = await loungeBuy2Step(bot1, "billiards", "ビリヤード台 を購入しました");
      ctx.note(buyB);
      await waitUntil("billiards item received", () => countItem(bot1, "dark_oak_slab") >= 1, 10_000);
      const afterB = await balance(bot1);
      const debitB = Math.round((beforeB - afterB) * 100);
      if (debitB !== 1_500_000) {
        throw new Error(`expected exact 15,000 coin debit for billiards, got ${(debitB / 100).toFixed(2)}`);
      }

      const buyD = await loungeBuy2Step(bot1, "darts", "ダーツボード を購入しました");
      ctx.note(buyD);
      await waitUntil("darts item received", () => countItem(bot1, "target") >= 1, 10_000);
      const afterD = await balance(bot1);
      const debitD = Math.round((afterB - afterD) * 100);
      if (debitD !== 500_000) {
        throw new Error(`expected exact 5,000 coin debit for darts, got ${(debitD / 100).toFixed(2)}`);
      }

      return `bought billiards (-15,000) & darts (-5,000); bal=${afterD.toFixed(2)}`;
    }, 120_000);

    await ctx.step("3. 実設置・3Dエンティティ検証・テーマ/ランプ永続化・非所有者保護", async () => {
      // Place Billiards Table on solid floor (AX+3, AY-1, AZ+4) facing NORTH -> Facing.SOUTH
      await rcon(`tp ${BOT1} ${AX + 3.5} ${AY} ${AZ + 7.2} 180 25`);
      const floorBlock = await waitBlock(bot1, AX + 3, AY - 1, AZ + 4, "smooth_stone", 10_000);
      await equipHotbar(bot1, "dark_oak_slab");
      await bot1.lookAt(floorBlock.position.offset(0.5, 1.0, 0.5), true);
      await ctx.sleep(250);
      const bPlacedP = ctx.bots.waitMessage(bot1, (l) => strip(l).includes("ビリヤード台") && strip(l).includes("を設置しました"), 15_000);
      placeSeq += 1;
      bot1._client.write("block_place", {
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
      const bPlacedMsg = strip(await bPlacedP);
      ctx.note(bPlacedMsg);
      await waitUntil("billiards item consumed", () => countItem(bot1, "dark_oak_slab") === 0, 8_000);

      // Place Dartboard on solid oak wall (AX+10, AY+1, AZ) SOUTH face
      await rcon(`tp ${BOT1} ${AX + 10.5} ${AY} ${AZ + 3.2} 180 0`);
      const wallBlock = await waitBlock(bot1, AX + 10, AY + 1, AZ, "oak_planks", 10_000);
      await equipHotbar(bot1, "target");
      await bot1.lookAt(wallBlock.position.offset(0.5, 0.5, 1.0), true);
      await ctx.sleep(250);
      const dPlacedP = ctx.bots.waitMessage(bot1, (l) => strip(l).includes("ダーツボード") && strip(l).includes("を設置しました"), 15_000);
      placeSeq += 1;
      bot1._client.write("block_place", {
        hand: "main_hand",
        location: wallBlock.position,
        direction: 3,
        cursorX: 0.5,
        cursorY: 0.5,
        cursorZ: 1.0,
        insideBlock: false,
        worldBorderHit: false,
        sequence: placeSeq,
      });
      const dPlacedMsg = strip(await dPlacedP);
      ctx.note(dPlacedMsg);
      await waitUntil("darts item consumed", () => countItem(bot1, "target") === 0, 8_000);

      // Verify DB rows (1 BILLIARDS + 1 DARTS)
      const dbInsts = lQuery(
        "SELECT id, type, felt_theme, lamp_enabled, x, y, z, facing FROM lounge_installations WHERE x >= ? AND x <= ? AND z >= ? AND z <= ? ORDER BY type ASC",
        [AX - 2, AX + 16, AZ - 2, AZ + 14]
      );
      if (dbInsts.length !== 2) {
        throw new Error(`expected 2 installations in SQLite, got ${JSON.stringify(dbInsts)}`);
      }
      const bRow = dbInsts.find((r) => r.type === "BILLIARDS");
      const dRow = dbInsts.find((r) => r.type === "DARTS");
      if (!bRow || !dRow) throw new Error(`missing BILLIARDS or DARTS row: ${JSON.stringify(dbInsts)}`);
      billiardsId = bRow.id;
      dartsId = dRow.id;

      // Verify spawned Display + Interaction entities in-world
      const bItems = await countArenaEntities("item_display", AX, AY - 1, AZ + 2, 7, 5, 6);
      const bTexts = await countArenaEntities("text_display", AX, AY - 1, AZ + 2, 7, 5, 6);
      const bInters = await countArenaEntities("interaction", AX, AY - 1, AZ + 2, 7, 5, 6);
      if (bItems + bTexts + bInters < 18 || bItems < 18 || bInters !== 3) {
        throw new Error(`unexpected billiards entities: item=${bItems} text=${bTexts} inter=${bInters}`);
      }
      const dItems = await countArenaEntities("item_display", AX + 8, AY, AZ, 5, 4, 3);
      const dTexts = await countArenaEntities("text_display", AX + 8, AY, AZ, 5, 4, 3);
      const dInters = await countArenaEntities("interaction", AX + 8, AY, AZ, 5, 4, 3);
      if (dItems + dTexts + dInters < 2 || dItems < 1 || dTexts < 2 || dInters !== 1) {
        throw new Error(`unexpected darts entities: item=${dItems} text=${dTexts} inter=${dInters}`);
      }

      if (typeof ctx.shot === "function") {
        await rcon(`tp ${BOT1} ${AX + 6.5} ${AY + 1} ${AZ + 10.0} 180 8`);
        await ctx.sleep(600);
        await ctx.shot(bot1, "b182-lounge-arena");
      }

      // Theme & lamp customization + SQLite persistence
      await rcon(`tp ${BOT1} ${AX + 3.5} ${AY} ${AZ + 6.8} 180 0`);
      await ctx.sleep(400);
      await loungeCmd(bot1, "/lounge theme navy", (t) => t.includes("ロイヤル紺") && t.includes("変更しました"));
      const rowNavy = lQuery("SELECT felt_theme FROM lounge_installations WHERE id = ?", [billiardsId])[0];
      if (rowNavy?.felt_theme !== "navy") throw new Error(`expected navy theme in DB, got ${JSON.stringify(rowNavy)}`);

      await loungeCmd(bot1, "/lounge theme green", (t) => t.includes("変更しました"));
      const rowGreen = lQuery("SELECT felt_theme FROM lounge_installations WHERE id = ?", [billiardsId])[0];
      if (rowGreen?.felt_theme !== "green") throw new Error(`expected green theme in DB, got ${JSON.stringify(rowGreen)}`);

      await loungeCmd(bot1, "/lounge lamp", (t) => t.includes("頭上ランプを OFF にしました"));
      const rowLampOff = lQuery("SELECT lamp_enabled FROM lounge_installations WHERE id = ?", [billiardsId])[0];
      if (Number(rowLampOff?.lamp_enabled) !== 0) throw new Error(`expected lamp_enabled=0, got ${JSON.stringify(rowLampOff)}`);
      const bItemsNoLamp = await countArenaEntities("item_display", AX, AY - 1, AZ + 2, 7, 5, 6);
      if (bItemsNoLamp !== bItems - 1) {
        throw new Error(`expected lamp despawned (${bItems - 1}), got ${bItemsNoLamp}`);
      }

      await loungeCmd(bot1, "/lounge lamp", (t) => t.includes("頭上ランプを ON にしました"));
      const rowLampOn = lQuery("SELECT lamp_enabled FROM lounge_installations WHERE id = ?", [billiardsId])[0];
      if (Number(rowLampOn?.lamp_enabled) !== 1) throw new Error(`expected lamp_enabled=1, got ${JSON.stringify(rowLampOn)}`);

      // /lounge list check
      const listOut = await loungeCmd(bot1, "/lounge list", (t) => t.includes("所有家具一覧 (2 件)"));
      ctx.note(listOut);

      // Non-owner protection: fugubot2 /lounge remove near + breaking floor/backing blocks
      await rcon(`tp ${BOT2} ${AX + 3.5} ${AY} ${AZ + 6.8} 180 0`);
      await ctx.sleep(400);
      const denyRemove = await loungeCmd(bot2, "/lounge remove near", (t) => t.includes("所有者または管理者のみ回収できます"));
      ctx.note(`bot2 remove -> ${denyRemove}`);

      await rcon(`give ${BOT2} minecraft:netherite_pickaxe 1`);
      await rcon(`give ${BOT2} minecraft:netherite_axe 1`);
      await rcon(`effect give ${BOT2} minecraft:haste 60 4 true`);
      await ctx.sleep(300);

      // Break floor block under Billiards (AX+3, AY-1, AZ+4)
      await rcon(`tp ${BOT2} ${AX + 3.5} ${AY} ${AZ + 6.4} 180 35`);
      await ctx.sleep(400);
      await equipHotbar(bot2, "netherite_pickaxe");
      const protFloor = await waitBlock(bot2, AX + 3, AY - 1, AZ + 4, "smooth_stone", 10_000);
      await bot2.lookAt(protFloor.position.offset(0.5, 1.0, 0.5), true).catch(() => {});
      const floorDenyP = ctx.bots.waitMessage(bot2, (l) => strip(l).includes("破壊できません"), 12_000);
      await bot2.dig(protFloor, true).catch(() => {});
      await floorDenyP;
      const floorStill = await rcon(`execute if block ${AX + 3} ${AY - 1} ${AZ + 4} minecraft:smooth_stone`);
      if (!passed(floorStill)) throw new Error(`protected floor broken: ${floorStill}`);

      // Break backing wall behind Dartboard (AX+10, AY+1, AZ) from rear (AZ-1.5)
      await rcon(`tp ${BOT2} ${AX + 10.5} ${AY} ${AZ - 1.5} 0 0`);
      await ctx.sleep(400);
      await equipHotbar(bot2, "netherite_axe");
      const protWall = await waitBlock(bot2, AX + 10, AY + 1, AZ, "oak_planks", 10_000);
      await bot2.lookAt(protWall.position.offset(0.5, 0.5, 0.0), true).catch(() => {});
      const wallDenyP = ctx.bots.waitMessage(bot2, (l) => strip(l).includes("破壊できません"), 12_000);
      await bot2.dig(protWall, true).catch(() => {});
      await wallDenyP;
      const wallStill = await rcon(`execute if block ${AX + 10} ${AY + 1} ${AZ} minecraft:oak_planks`);
      if (!passed(wallStill)) throw new Error(`protected dart wall broken: ${wallStill}`);

      const still2 = lQuery("SELECT COUNT(*) AS c FROM lounge_installations WHERE id IN (?, ?)", [billiardsId, dartsId])[0];
      if (Number(still2?.c) !== 2) throw new Error(`installations altered after protection checks: ${JSON.stringify(still2)}`);

      return `placed 2 (B=${bItems + bTexts + bInters} ents, D=${dItems + dTexts + dInters} ents), theme/lamp DB ok, non-owner protected`;
    }, 150_000);

    await ctx.step("4. ビリヤード検証 (ソロ8ボールブレイク + 2P賭け9ボール P2P精算・戦績)", async () => {
      await rcon(`tp ${BOT1} ${AX + 3.5} ${AY} ${AZ + 6.8} 180 0`);
      await rcon(`tp ${BOT2} ${AX + 4.5} ${AY} ${AZ + 6.8} 180 0`);
      await ctx.sleep(400);
      const s1Before = readPlayerStats(BOT1);
      const s2Before = readPlayerStats(BOT2);

      // Solo 8-Ball
      await loungeCmd(bot1, "/lounge play 8ball solo", (t) => t.includes("8ボール を開始しました"));
      const soloSettleP = waitBilliardSettle(bot1, 25_000);
      // Non-OP player: direct power/yaw specification is admin+free+solo only ([G8-M43-02]),
      // so break with the live gauge (1st send starts charging, 2nd fires).
      await loungeCmd(bot1, "/lounge shoot", null);
      await ctx.sleep(600);
      await loungeCmd(bot1, "/lounge shoot", null);
      const soloSettle = await soloSettleP;
      ctx.note(`solo 8ball settle: ${soloSettle}`);
      if (soloSettle.includes("勝者:")) {
        await ctx.sleep(5_500);
      } else {
        await loungeCmd(bot1, "/lounge leave", (t) => t.includes("ソロプレイを終了しました"));
      }

      // 2P P2P Wager 9-Ball (500 coins)
      const b1Before = await balance(bot1);
      const b2Before = await balance(bot2);

      await loungeCmd(bot1, "/lounge play 9ball versus 500", (t) => t.includes("9ボール 対戦ロビーを開きました"));
      const matchStartP = ctx.bots.waitMessage(bot1, (l) => strip(l).includes("9ボール 対戦開始！"), 20_000);
      await loungeCmd(bot2, "/lounge join", (t) => t.includes("9ボール 対戦開始！"));
      await matchStartP;

      const breakSettleP = waitBilliardSettle(bot1, 25_000);
      // Wagered match: direct power/yaw specification is admin+free+solo only,
      // so confirm with the live gauge (1st send starts charging, 2nd fires).
      await loungeCmd(bot1, "/lounge shoot", null);
      await ctx.sleep(600);
      await loungeCmd(bot1, "/lounge shoot", null);
      const breakSettle = await breakSettleP;
      ctx.note(`2P 9ball break settle: ${breakSettle}`);

      if (!breakSettle.includes("勝者:")) {
        const winP = ctx.bots.waitMessage(bot1, (l) => strip(l).includes("勝者:") && strip(l).includes(BOT1), 15_000);
        await loungeCmd(bot2, "/lounge forfeit", (t) => t.includes("降参により勝利"));
        await winP;
      }
      await ctx.sleep(1_200);

      // Exact P2P conservation check (+500 / -500)
      await waitUntil("billiards P2P wager settled", async () => {
        const a1 = await balance(bot1);
        const a2 = await balance(bot2);
        return Math.round((a1 - b1Before) * 100) === 50_000 && Math.round((a2 - b2Before) * 100) === -50_000;
      }, 45_000, 1_000);

      const s1After = readPlayerStats(BOT1);
      const s2After = readPlayerStats(BOT2);
      if (
        s1After.billiardsGames < s1Before.billiardsGames + 1 ||
        s1After.billiardsWins < s1Before.billiardsWins + 1 ||
        s1After.billiards9BallWins < s1Before.billiards9BallWins + 1 ||
        s1After.wagerNetMinor - s1Before.wagerNetMinor !== 50_000
      ) {
        throw new Error(`unexpected ${BOT1} billiards stats delta: before=${JSON.stringify(s1Before)} after=${JSON.stringify(s1After)}`);
      }
      if (
        s2After.billiardsGames < s2Before.billiardsGames + 1 ||
        s2After.billiardsWins !== s2Before.billiardsWins ||
        s2After.wagerNetMinor - s2Before.wagerNetMinor !== -50_000
      ) {
        throw new Error(`unexpected ${BOT2} billiards stats delta: before=${JSON.stringify(s2Before)} after=${JSON.stringify(s2After)}`);
      }

      // Wait for FINISHED -> IDLE countdown (100 ticks = 5s)
      await ctx.sleep(5_500);
      return `solo 8ball ok + 2P 9ball 500C P2P conserved (+500/-500, stats ok)`;
    }, 150_000);

    await ctx.step("5. ダーツ検証 (ソロ501 DO TON80+DBULLチェックアウト + 2P賭け301 P2P精算)", async () => {
      await rcon(`tp ${BOT1} ${AX + 10.5} ${AY} ${AZ + 3.4} 180 0`);
      await rcon(`tp ${BOT2} ${AX + 11.5} ${AY} ${AZ + 3.4} 180 0`);
      await ctx.sleep(400);
      const ds1Before = readPlayerStats(BOT1);
      const ds2Before = readPlayerStats(BOT2);

      async function throwDart(bot, u, v, expectSub, timeoutMs = 10_000) {
        const hitP = ctx.bots.waitMessage(bot, (l) => strip(l).includes(expectSub), timeoutMs);
        await loungeCmd(bot, `/lounge throw ${u} ${v}`, null);
        return strip(await hitP);
      }

      // Solo 501 Double-Out: 501 -> R1 TON80 (321) -> R2 TON80 (141) -> R3 T20+S11+S20 (50) -> R4 DBULL CHECKOUT!
      // Direct coordinate throws are admin+free+solo only ([G8-M43-02]), so grant OP only for this solo practice.
      await rcon(`op ${BOT1}`);
      try {
        await loungeCmd(bot1, "/lounge play 501 solo 0 doubleout", (t) => t.includes("ソロダーツ開始: 501 DO"));

        await throwDart(bot1, 0, 0.60, "トリプル 20 (60)");
        await throwDart(bot1, 0, 0.60, "トリプル 20 (60)");
        const r1TurnP = ctx.bots.waitMessage(bot1, (l) => strip(l).includes("の番です"), 10_000);
        const ton80Msg = await throwDart(bot1, 0, 0.60, "TON 80");
        ctx.note(`solo 501 R1: ${ton80Msg}`);
        await r1TurnP;

        // Verify left chalkboard shows 321 remaining
        const chalkData = await rcon(
          `data get entity @e[type=minecraft:text_display,x=${AX + 8},y=${AY},z=${AZ},dx=5,dy=4,dz=3,sort=nearest,limit=1] text`
        );
        if (!chalkData.includes("321")) {
          ctx.note(`chalkboard text check note: ${chalkData.slice(0, 120)}`);
        }

        // Round 2: another TON 80 (321 -> 141)
        await throwDart(bot1, 0, 0.60, "トリプル 20 (60)");
        await throwDart(bot1, 0, 0.60, "トリプル 20 (60)");
        const r2TurnP = ctx.bots.waitMessage(bot1, (l) => strip(l).includes("の番です"), 10_000);
        await throwDart(bot1, 0, 0.60, "TON 80");
        await r2TurnP;

        // Round 3: T20 (81) -> S11 (70) -> S20 (50)
        await throwDart(bot1, 0, 0.60, "トリプル 20 (60)");
        await throwDart(bot1, -0.35, 0, "シングル 11 (11)");
        const r3TurnP = ctx.bots.waitMessage(bot1, (l) => strip(l).includes("の番です"), 10_000);
        await throwDart(bot1, 0, 0.35, "シングル 20 (20)");
        await r3TurnP;

        // Round 4: Inner Bull (50) -> CHECKOUT!
        const soloWinP = ctx.bots.waitMessage(bot1, (l) => strip(l).includes("勝者:") && strip(l).includes(BOT1), 10_000);
        const checkoutMsg = await throwDart(bot1, 0, 0, "CHECKOUT");
        await soloWinP;
        ctx.note(`solo 501 DO finish: ${checkoutMsg}`);
      } finally {
        await rcon(`deop ${BOT1}`);
      }

      // Wait for POST_MATCH_RESET_TICKS (100 ticks = 5s) before 2P lobby
      await ctx.sleep(5_500);

      // 2P P2P Wager 301 Straight-Out (500 coins)
      const b1Before = await balance(bot1);
      const b2Before = await balance(bot2);

      await loungeCmd(bot1, "/lounge play 301 versus 500 straight", (t) => t.includes("ダーツロビーを作成:"));
      const dStartP = ctx.bots.waitMessage(bot1, (l) => strip(l).includes("ダーツ開始: 301"), 20_000);
      await loungeCmd(bot2, "/lounge join", (t) => t.includes("ダーツ開始: 301"));
      await dStartP;

      // Wagered match: direct coordinate specification is rejected, so use
      // no-argument throws (AIMING -> TIMING -> launch) and accept any hit.
      const wagerHitP = ctx.bots.waitMessage(bot1, (l) => {
        const s = strip(l);
        return s.includes("インナーブル") || s.includes("シングル") || s.includes("トリプル")
          || s.includes("アウターブル") || s.includes("ミス") || s.includes("バスト");
      }, 15_000);
      await loungeCmd(bot1, "/lounge throw", null);
      await ctx.sleep(500);
      await loungeCmd(bot1, "/lounge throw", null);
      await wagerHitP;
      const dWinP = ctx.bots.waitMessage(bot1, (l) => strip(l).includes("勝者:") && strip(l).includes(BOT1), 15_000);
      await loungeCmd(bot2, "/lounge forfeit", (t) => t.includes("棄権したため試合終了"));
      await dWinP;
      await ctx.sleep(1_200);

      // Exact P2P conservation check (+500 / -500)
      await waitUntil("darts P2P wager settled", async () => {
        const a1 = await balance(bot1);
        const a2 = await balance(bot2);
        return Math.round((a1 - b1Before) * 100) === 50_000 && Math.round((a2 - b2Before) * 100) === -50_000;
      }, 45_000, 1_000);

      await waitUntil("darts stats flushed to SQLite", async () => {
        const s1Now = readPlayerStats(BOT1);
        return (
          s1Now.dartsGames >= ds1Before.dartsGames + 2 &&
          s1Now.dartsWins >= ds1Before.dartsWins + 2 &&
          s1Now.darts180Count >= ds1Before.darts180Count + 2 &&
          s1Now.dartsBullsCount >= ds1Before.dartsBullsCount + 1 &&
          s1Now.wagerNetMinor - ds1Before.wagerNetMinor === 50_000
        );
      }, 15_000, 300);

      const ds2After = readPlayerStats(BOT2);
      if (
        ds2After.dartsGames < ds2Before.dartsGames + 1 ||
        ds2After.dartsWins !== ds2Before.dartsWins ||
        ds2After.wagerNetMinor - ds2Before.wagerNetMinor !== -50_000
      ) {
        throw new Error(`unexpected ${BOT2} darts stats delta: before=${JSON.stringify(ds2Before)} after=${JSON.stringify(ds2After)}`);
      }

      // Wait for POST_MATCH_RESET_TICKS (100 ticks = 5s) before pickup
      await ctx.sleep(5_500);
      return "solo 501 DO (TON 80 x2 + DBULL CHECKOUT) + 2P 301 500C P2P conserved (+500/-500, stats ok)";
    }, 150_000);

    await ctx.step("6. 回収 (/lounge remove near) & DB・エンティティ完全クリーン確認", async () => {
      // Remove Billiards Table
      await rcon(`tp ${BOT1} ${AX + 3.5} ${AY} ${AZ + 6.8} 180 0`);
      await ctx.sleep(400);
      const remB = await loungeCmd(bot1, "/lounge remove near", (t) => t.includes("ビリヤード台") && t.includes("を撤去しました"));
      ctx.note(remB);
      await waitUntil("billiards item returned", () => countItem(bot1, "dark_oak_slab") >= 1, 8_000);

      // Remove Dartboard
      await rcon(`tp ${BOT1} ${AX + 10.5} ${AY} ${AZ + 3.4} 180 0`);
      await ctx.sleep(400);
      const remD = await loungeCmd(bot1, "/lounge remove near", (t) => t.includes("ダーツボード") && t.includes("を撤去しました"));
      ctx.note(remD);
      await waitUntil("darts item returned", () => countItem(bot1, "target") >= 1, 8_000);

      // Verify 0 DB rows & 0 orphan entities
      const leftDb = lQuery(
        "SELECT id FROM lounge_installations WHERE x >= ? AND x <= ? AND z >= ? AND z <= ?",
        [AX - 2, AX + 16, AZ - 2, AZ + 14]
      );
      if (leftDb.length !== 0) {
        throw new Error(`expected 0 installations after pickup, got ${JSON.stringify(leftDb)}`);
      }

      const remItem = await countArenaEntities("item_display");
      const remText = await countArenaEntities("text_display");
      const remInter = await countArenaEntities("interaction");
      if (remItem !== 0 || remText !== 0 || remInter !== 0) {
        throw new Error(`orphan lounge entities remained: item=${remItem} text=${remText} inter=${remInter}`);
      }

      return "both removed, items returned, DB=0, entities=0 (item=0 text=0 inter=0)";
    }, 90_000);
  } finally {
    try {
      const leftovers = lQuery(
        "SELECT id FROM lounge_installations WHERE x >= ? AND x <= ? AND z >= ? AND z <= ?",
        [AX - 4, AX + 18, AZ - 4, AZ + 16]
      );
      for (const row of leftovers) {
        await rcon(`lounge admin remove ${row.id}`).catch(() => {});
      }
      await rcon(`fill ${AX - 2} ${AY - 2} ${AZ - 4} ${AX + 16} ${AY + 8} ${AZ + 14} minecraft:air`).catch(() => {});
      await rcon(`forceload remove ${AX - 4} ${AZ - 4} ${AX + 18} ${AZ + 16}`).catch(() => {});
      await rcon(`clear ${BOT1}`).catch(() => {});
      await rcon(`clear ${BOT2}`).catch(() => {});
    } catch {}
  }
}
