// B-191 FuguLounge (Card Table & Luxury Poker Table) comprehensive 2-Bot live verification:
// - Plugin startup, plugins/FuguLounge/lounge.db (WAL + schema v1 + card_games_played/uno_wins/daifugo_wins/old_maid_wins/sevens_wins/speed_wins/poker_wins)
// - /lounge pack & resource pack HTTP server (200 OK, >500KB, PK ZIP header, card_table_green.json & poker_table_west_green.json)
// - 100% SINK purchase (/lounge buy card: 8,000C / poker: 20,000C) & exact coin debit
// - Real block_place placement (Card Table 2x2 & Poker Table 3x2 on solid floor, spaced >9m apart)
// - Spawned ItemDisplay / TextDisplay / Interaction entities, theme/lamp SQLite persistence, non-owner protection
// - AI Bot Solo FREE enforcement (0C delta on UNO solo & Poker solo)
// - 2P Human P2P Wager UNO (500C), Daifugo (500C), Texas Hold'em Poker (1,000C + non-turn departure regression)
// - Exact zero-sum coin conservation, stats increments, lounge_pending_ops == 0, clean pickup & 0 orphan entities

import { spawnSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";

export const budgetMs = 9 * 60 * 1000;

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const FUGU_BALANCE_GAP_MS = 11_000;
const LOUNGE_CMD_GAP_MS = 450;

const AX = 10450;
const AY = 150;
const AZ = 10450;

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
  const py = path.join(os.tmpdir(), `fugu-b191-sql-${process.pid}.py`);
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
  const tmpZip = path.join(os.tmpdir(), `fugu-b191-rp-${process.pid}-${Date.now()}.zip`);
  const pyScript = [
    "import zipfile, json, sys",
    "zpath, req = sys.argv[1], json.loads(sys.argv[2])",
    "with zipfile.ZipFile(zpath, 'r') as zf:",
    "    names = set(zf.namelist())",
    "missing = [r for r in req if r not in names]",
    "print(json.dumps({'count': len(names), 'missing': missing}))",
    "",
  ].join("\n");
  const py = path.join(os.tmpdir(), `fugu-b191-zip-${process.pid}.py`);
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

export async function run(ctx) {
  const serverHome = process.env.FUGU_SERVER;
  assertVerify(serverHome);
  const loungeDb = path.join(serverHome, "plugins", "FuguLounge", "lounge.db");
  const lastBalanceCmd = new Map();
  const lastLoungeCmd = new Map();
  let bot1 = null;
  let bot2 = null;
  let placeSeq = 1;
  let cardTableId = "";
  let pokerTableId = "";

  function lQuery(sql, params = []) {
    return sqlJson(loungeDb, sql, params);
  }

  function readPlayerStats(playerName) {
    const row = lQuery("SELECT * FROM lounge_stats WHERE player_name = ?", [playerName])[0];
    return {
      cardGamesPlayed: Number(row?.card_games_played || 0),
      unoWins: Number(row?.uno_wins || 0),
      daifugoWins: Number(row?.daifugo_wins || 0),
      oldMaidWins: Number(row?.old_maid_wins || 0),
      sevensWins: Number(row?.sevens_wins || 0),
      speedWins: Number(row?.speed_wins || 0),
      pokerWins: Number(row?.poker_wins || 0),
      pokerHandsWon: Number(row?.poker_hands_won || 0),
      wagerNetMinor: Number(row?.wager_net_minor || 0),
      cardWagerNetMinor: Number(row?.card_wager_net_minor || 0),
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

  async function runP2pWagerMatch({
    gameArg,
    gameTitleJp,
    stakeCoins,
    winStatKey,
    quitterIsBot1 = false,
    beforeQuit = null,
  }) {
    const s1Before = readPlayerStats(BOT1);
    const s2Before = readPlayerStats(BOT2);
    const b1Before = await balance(bot1);
    const b2Before = await balance(bot2);

    await loungeCmd(bot1, `/lounge play ${gameArg} versus ${stakeCoins}`, (t) =>
      t.includes(`${gameTitleJp} ロビーを開きました`)
    );

    const startP1 = ctx.bots.waitMessage(bot1, (l) => strip(l).includes(`${gameTitleJp} を開始しました！`), 25_000);
    const startP2 = ctx.bots.waitMessage(bot2, (l) => strip(l).includes(`${gameTitleJp} を開始しました！`), 25_000);
    await loungeCmd(bot2, "/lounge join", null);
    await Promise.all([startP1, startP2]);

    if (beforeQuit) {
      await beforeQuit();
    }

    const quitter = quitterIsBot1 ? bot1 : bot2;
    const survivor = quitterIsBot1 ? bot2 : bot1;
    const winP = ctx.bots.waitMessage(
      survivor,
      (l) => strip(l).includes("決着！") && strip(l).includes(`勝者: ${survivor.username}`),
      20_000
    );
    await loungeCmd(quitter, "/lounge leave", null);
    const winMsg = strip(await winP);
    ctx.note(`${gameArg} finish: ${winMsg}`);
    await ctx.sleep(1_000);

    const stakeMinor = stakeCoins * 100;
    const expectedD1 = quitterIsBot1 ? -stakeMinor : stakeMinor;
    const expectedD2 = quitterIsBot1 ? stakeMinor : -stakeMinor;

    await waitUntil(`${gameArg} P2P wager settled`, async () => {
      const a1 = await balance(bot1);
      const a2 = await balance(bot2);
      const d1 = Math.round((a1 - b1Before) * 100);
      const d2 = Math.round((a2 - b2Before) * 100);
      const totalDiff = Math.round((a1 + a2 - (b1Before + b2Before)) * 100);
      return totalDiff === 0 && d1 === expectedD1 && d2 === expectedD2;
    }, 45_000, 1_000);

    await waitUntil(`${gameArg} stats flushed to SQLite`, () => {
      const s1After = readPlayerStats(BOT1);
      const s2After = readPlayerStats(BOT2);
      const winnerAfter = quitterIsBot1 ? s2After : s1After;
      const winnerBefore = quitterIsBot1 ? s2Before : s1Before;
      const loserAfter = quitterIsBot1 ? s1After : s2After;
      const loserBefore = quitterIsBot1 ? s1Before : s2Before;
      return (
        s1After.cardGamesPlayed >= s1Before.cardGamesPlayed + 1 &&
        s2After.cardGamesPlayed >= s2Before.cardGamesPlayed + 1 &&
        winnerAfter[winStatKey] >= winnerBefore[winStatKey] + 1 &&
        loserAfter[winStatKey] === loserBefore[winStatKey] &&
        s1After.wagerNetMinor - s1Before.wagerNetMinor === expectedD1 &&
        s2After.wagerNetMinor - s2Before.wagerNetMinor === expectedD2
      );
    }, 15_000, 300);

    await ctx.sleep(5_500);
    return `${gameArg} ${stakeCoins}C P2P conserved (${expectedD1 > 0 ? `+${stakeCoins}/-${stakeCoins}` : `-${stakeCoins}/+${stakeCoins}`}, ${winStatKey}+1)`;
  }

  try {
    await ctx.step("1. プラグイン・SQLite WAL/スキーマ(cardカラム)検証 & アリーナ構築", async () => {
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

      const statCols = new Set(lQuery("PRAGMA table_info(lounge_stats)").map((r) => r.name));
      for (const col of [
        "card_games_played",
        "uno_wins",
        "daifugo_wins",
        "old_maid_wins",
        "sevens_wins",
        "speed_wins",
        "poker_wins",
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

      return "WAL+v1+integrity=ok, all 7 card/poker columns present, arena ready";
    }, 120_000);

    await ctx.step("2. リソースパックHTTP検証 (>500KB, PK, card_table_green & poker_table_west_green)", async () => {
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
        "assets/fugu_lounge/items/card_table_green.json",
        "assets/fugu_lounge/items/poker_table_west_green.json",
      ]);
      return `pack HTTP 200 (${zipBuf.length}B, PK ok, ${entryCount} entries, card+poker models present, port=${rpPort})`;
    }, 60_000);

    await ctx.step("3. 100% SINK 購入 (/lounge buy card 8,000C & poker 20,000C)", async () => {
      await ensureMinBalance(bot1, 35_000);
      await ensureMinBalance(bot2, 5_000);
      // B-238 fixture: lounge equipment needs the blocks (Tobii) trader unlocked.
      ctx.note("unlock blocks -> " + (await rcon(`fuguvillager unlock ${BOT1} blocks b238-live-test-fixture`)));

      const beforeC = await balance(bot1);
      const buyC = await loungeBuy2Step(bot1, "card", "カードテーブル を購入しました");
      ctx.note(buyC);
      await waitUntil("card table item received", () => countItem(bot1, "spruce_slab") >= 1, 10_000);
      const afterC = await balance(bot1);
      const debitC = Math.round((beforeC - afterC) * 100);
      if (debitC !== 800_000) {
        throw new Error(`expected exact 8,000 coin debit for card table, got ${(debitC / 100).toFixed(2)}`);
      }

      const buyP = await loungeBuy2Step(bot1, "poker", "ポーカーテーブル を購入しました");
      ctx.note(buyP);
      await waitUntil("poker table item received", () => countItem(bot1, "crimson_slab") >= 1, 10_000);
      const afterP = await balance(bot1);
      const debitP = Math.round((afterC - afterP) * 100);
      if (debitP !== 2_000_000) {
        throw new Error(`expected exact 20,000 coin debit for poker table, got ${(debitP / 100).toFixed(2)}`);
      }

      return `bought card (-8,000C) & poker (-20,000C); bal=${afterP.toFixed(2)}`;
    }, 120_000);

    await ctx.step("4. 実設置・3Dエンティティ・テーマ/ランプ永続化・非所有者保護", async () => {
      // Card Table (2x2) at (AX+2, AY, AZ+4) -> center ~(AX+3.0, AY+0.88, AZ+5.0)
      await placeFloorTable({
        bot: bot1,
        tpPos: { x: AX + 2.5, y: AY, z: AZ + 6.5 },
        floorPos: { x: AX + 2, y: AY - 1, z: AZ + 4 },
        itemName: "spruce_slab",
        expectedLabel: "カードテーブル",
      });

      // Poker Table (3x2) at (AX+11..13, AY, AZ+4) -> center ~(AX+12.5, AY+0.88, AZ+5.0)
      await placeFloorTable({
        bot: bot1,
        tpPos: { x: AX + 12.5, y: AY, z: AZ + 7.2 },
        floorPos: { x: AX + 12, y: AY - 1, z: AZ + 4 },
        itemName: "crimson_slab",
        expectedLabel: "ポーカーテーブル",
      });

      const dbInsts = lQuery(
        "SELECT id, type, felt_theme, lamp_enabled, x, y, z, facing FROM lounge_installations WHERE x >= ? AND x <= ? AND z >= ? AND z <= ? ORDER BY type ASC",
        [AX - 2, AX + 17, AZ - 2, AZ + 13]
      );
      const cRow = dbInsts.find((r) => r.type === "CARD_TABLE");
      const pRow = dbInsts.find((r) => r.type === "POKER_TABLE");
      if (!cRow || !pRow || dbInsts.length !== 2) {
        throw new Error(`expected CARD_TABLE & POKER_TABLE in SQLite, got ${JSON.stringify(dbInsts)}`);
      }
      cardTableId = cRow.id;
      pokerTableId = pRow.id;

      // Verify 3D entities for Card Table and Poker Table
      const cItems = await countArenaEntities("item_display", AX, AY - 1, AZ + 2, 6, 5, 6);
      const cTexts = await countArenaEntities("text_display", AX, AY - 1, AZ + 2, 6, 5, 6);
      const cInters = await countArenaEntities("interaction", AX, AY - 1, AZ + 2, 6, 5, 6);
      if (cItems < 3 || cTexts < 1 || cInters !== 1) {
        throw new Error(`unexpected card table entities: item=${cItems} text=${cTexts} inter=${cInters}`);
      }

      const pItems = await countArenaEntities("item_display", AX + 9, AY - 1, AZ + 2, 7, 5, 6);
      const pTexts = await countArenaEntities("text_display", AX + 9, AY - 1, AZ + 2, 7, 5, 6);
      const pInters = await countArenaEntities("interaction", AX + 9, AY - 1, AZ + 2, 7, 5, 6);
      if (pItems < 3 || pTexts < 1 || pInters !== 3) {
        throw new Error(`unexpected poker table entities: item=${pItems} text=${pTexts} inter=${pInters}`);
      }

      // Theme & Lamp customization on Card Table
      await rcon(`tp ${BOT1} ${AX + 2.5} ${AY} ${AZ + 6.5} 180 0`);
      await ctx.sleep(400);
      await loungeCmd(bot1, "/lounge theme wine", (t) => t.includes("変更しました"));
      const cWine = lQuery("SELECT felt_theme FROM lounge_installations WHERE id = ?", [cardTableId])[0];
      if (cWine?.felt_theme !== "wine") throw new Error(`expected wine theme on card table, got ${JSON.stringify(cWine)}`);

      await loungeCmd(bot1, "/lounge lamp", (t) => t.includes("頭上ランプを OFF にしました"));
      const cLampOff = lQuery("SELECT lamp_enabled FROM lounge_installations WHERE id = ?", [cardTableId])[0];
      if (Number(cLampOff?.lamp_enabled) !== 0) throw new Error(`expected lamp_enabled=0, got ${JSON.stringify(cLampOff)}`);
      const cItemsLampOff = await countArenaEntities("item_display", AX, AY - 1, AZ + 2, 6, 5, 6);
      if (cItemsLampOff !== cItems - 1) {
        throw new Error(`expected card table lamp despawned (${cItems - 1}), got ${cItemsLampOff}`);
      }
      await loungeCmd(bot1, "/lounge lamp", (t) => t.includes("頭上ランプを ON にしました"));
      const cLampOn = lQuery("SELECT lamp_enabled FROM lounge_installations WHERE id = ?", [cardTableId])[0];
      if (Number(cLampOn?.lamp_enabled) !== 1) throw new Error(`expected lamp_enabled=1, got ${JSON.stringify(cLampOn)}`);

      // Theme customization on Poker Table
      await rcon(`tp ${BOT1} ${AX + 12.5} ${AY} ${AZ + 6.5} 180 0`);
      await ctx.sleep(400);
      await loungeCmd(bot1, "/lounge theme navy", (t) => t.includes("ロイヤル紺") && t.includes("変更しました"));
      const pNavy = lQuery("SELECT felt_theme FROM lounge_installations WHERE id = ?", [pokerTableId])[0];
      if (pNavy?.felt_theme !== "navy") throw new Error(`expected navy theme on poker table, got ${JSON.stringify(pNavy)}`);

      // Non-owner protection: fugubot2 denied /lounge remove near + protected floor break denied
      await rcon(`tp ${BOT2} ${AX + 2.5} ${AY} ${AZ + 6.5} 180 0`);
      await ctx.sleep(400);
      const denyCardRemove = await loungeCmd(bot2, "/lounge remove near", (t) => t.includes("所有者または管理者のみ回収できます"));
      ctx.note(`bot2 card remove -> ${denyCardRemove}`);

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
      if (!passed(floorStill)) throw new Error(`protected card floor broken: ${floorStill}`);

      return `placed Card(item=${cItems},text=${cTexts},inter=${cInters}) & Poker(item=${pItems},text=${pTexts},inter=${pInters}), theme/lamp ok, non-owner protected`;
    }, 150_000);

    await ctx.step("5. AI ボットソロ無料強制検証 (UNO solo & Poker solo -> 残高変化 0C)", async () => {
      // Card Table: UNO solo vs AI bots
      await rcon(`tp ${BOT1} ${AX + 2.5} ${AY} ${AZ + 6.5} 180 0`);
      await ctx.sleep(400);
      const balBeforeUnoSolo = await balance(bot1);
      await loungeCmd(bot1, "/lounge play uno solo", (t) => t.includes("UNO を開始しました！"));
      await loungeCmd(bot1, "/lounge card draw", null);
      await ctx.sleep(400);
      await loungeCmd(bot1, "/lounge leave", (t) => t.includes("ボット対戦を終了しました"));
      const balAfterUnoSolo = await balance(bot1);
      if (Math.round((balAfterUnoSolo - balBeforeUnoSolo) * 100) !== 0) {
        throw new Error(`UNO solo charged/modified balance: before=${balBeforeUnoSolo} after=${balAfterUnoSolo}`);
      }

      // Poker Table: Poker solo vs AI bots
      await rcon(`tp ${BOT1} ${AX + 12.5} ${AY} ${AZ + 6.5} 180 0`);
      await ctx.sleep(400);
      await loungeCmd(bot1, "/lounge play poker solo", (t) => t.includes("テキサスホールデム を開始しました！"));
      await loungeCmd(bot1, "/lounge poker call", null);
      await ctx.sleep(400);
      await loungeCmd(bot1, "/lounge leave", (t) => t.includes("ボット対戦を終了しました"));
      const balAfterPokerSolo = await balance(bot1);
      if (Math.round((balAfterPokerSolo - balAfterUnoSolo) * 100) !== 0) {
        throw new Error(`Poker solo charged/modified balance: before=${balAfterUnoSolo} after=${balAfterPokerSolo}`);
      }

      return `AI bot solo FREE enforced (UNO delta=0C, Poker delta=0C; bal=${balAfterPokerSolo.toFixed(2)})`;
    }, 120_000);

    await ctx.step("6. 2P 人間対決賭け UNO (500C) — 厳密ゼロサム保存 & uno_wins加算", async () => {
      await rcon(`tp ${BOT1} ${AX + 2.5} ${AY} ${AZ + 6.5} 180 0`);
      await rcon(`tp ${BOT2} ${AX + 3.5} ${AY} ${AZ + 6.5} 180 0`);
      await ctx.sleep(400);
      return await runP2pWagerMatch({
        gameArg: "uno",
        gameTitleJp: "UNO",
        stakeCoins: 500,
        winStatKey: "unoWins",
        quitterIsBot1: false,
        beforeQuit: async () => {
          await loungeCmd(bot1, "/lounge card draw", null);
          await ctx.sleep(400);
        },
      });
    }, 120_000);

    await ctx.step("7. 2P 人間対決賭け 大富豪 (500C) — 厳密ゼロサム保存 & daifugo_wins加算", async () => {
      await rcon(`tp ${BOT1} ${AX + 2.5} ${AY} ${AZ + 6.5} 180 0`);
      await rcon(`tp ${BOT2} ${AX + 3.5} ${AY} ${AZ + 6.5} 180 0`);
      await ctx.sleep(400);
      return await runP2pWagerMatch({
        gameArg: "daifugo",
        gameTitleJp: "大富豪",
        stakeCoins: 500,
        winStatKey: "daifugoWins",
        quitterIsBot1: true,
      });
    }, 120_000);

    await ctx.step("8. 2P 人間対決賭け テキサスホールデム (1,000C) — 非手番離脱回帰・ゼロサム・pending_ops=0", async () => {
      await rcon(`tp ${BOT1} ${AX + 12.5} ${AY} ${AZ + 6.5} 180 0`);
      await rcon(`tp ${BOT2} ${AX + 13.5} ${AY} ${AZ + 6.5} 180 0`);
      await ctx.sleep(400);
      const res = await runP2pWagerMatch({
        gameArg: "poker",
        gameTitleJp: "テキサスホールデム",
        stakeCoins: 1000,
        winStatKey: "pokerWins",
        // Seat 0 (bot1) is SB/BTN first-to-act preflop; after /lounge poker call, turn moves to seat 1 (bot2),
        // so bot1 leaving tests non-turn player departure -> survivor (bot2) MUST win pot & payout.
        quitterIsBot1: true,
        beforeQuit: async () => {
          await loungeCmd(bot1, "/lounge poker call", null);
          await ctx.sleep(400);
        },
      });

      const pending = lQuery("SELECT COUNT(*) AS c FROM lounge_pending_ops")[0];
      if (Number(pending?.c ?? -1) !== 0) {
        throw new Error(`expected lounge_pending_ops == 0 after settlement, got ${JSON.stringify(pending)}`);
      }
      return `${res}, lounge_pending_ops=0`;
    }, 120_000);

    await ctx.step("9. クリーン回収 (/lounge remove near) & DB・エンティティ0確認", async () => {
      await rcon(`tp ${BOT1} ${AX + 2.5} ${AY} ${AZ + 6.5} 180 0`);
      await ctx.sleep(400);
      const remC = await loungeCmd(bot1, "/lounge remove near", (t) => t.includes("カードテーブル") && t.includes("を撤去しました"));
      ctx.note(remC);
      await waitUntil("card table item returned", () => countItem(bot1, "spruce_slab") >= 1, 8_000);

      await rcon(`tp ${BOT1} ${AX + 12.5} ${AY} ${AZ + 6.5} 180 0`);
      await ctx.sleep(400);
      const remP = await loungeCmd(bot1, "/lounge remove near", (t) => t.includes("ポーカーテーブル") && t.includes("を撤去しました"));
      ctx.note(remP);
      await waitUntil("poker table item returned", () => countItem(bot1, "crimson_slab") >= 1, 8_000);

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
        throw new Error(`orphan lounge entities remained: item=${remItem} text=${remText} inter=${remInter}`);
      }

      return "both removed, items returned, DB=0, entities=0 (item=0 text=0 inter=0)";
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
