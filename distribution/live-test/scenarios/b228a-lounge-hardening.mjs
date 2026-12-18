// B-228a FuguLounge hardening comprehensive 2-Bot live verification (quality gate §5-3):
// - DB v2 / WAL / synchronous=FULL / wager_tx+wager_legs+claims tables / cointoss+chinchiro stat columns
// - LoungeClaimService purchase (4 tables, exact debits) + real block_place placement + non-owner protection
// - [G8-M43-02] wagered direct-specification rejection (even for OP) + 8m distance enforcement (billiards/darts)
// - [G8-M43-01] chinchiro wagered duel + mid-animation disconnect (no refund, recorded settlement completes, rejoin-safe)
// - [G8-M43-12/13] cointoss wagered duel to completion + /lounge stats cointoss/chinchiro/blackjack lines
// - [G8-M43-09] roulette 12m auto-unseat (remote command rejected, table removable after auto-unseat)
// - [G8-M43-06] poker HAND_OVER personal cashout with exact zero-sum conservation
// - Clean pickup: 0 installations, 0 pending ops, 0 orphan entities

import { spawnSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";

export const budgetMs = 10 * 60 * 1000;

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const FUGU_BALANCE_GAP_MS = 11_000;
const LOUNGE_CMD_GAP_MS = 450;

const AX = 10600;
const AY = 150;
const AZ = 10600;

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
  const py = path.join(os.tmpdir(), `fugu-b228a-sql-${process.pid}.py`);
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

export async function run(ctx) {
  const serverHome = process.env.FUGU_SERVER;
  assertVerify(serverHome);
  const loungeDb = path.join(serverHome, "plugins", "FuguLounge", "lounge.db");
  const lastBalanceCmd = new Map();
  const lastLoungeCmd = new Map();
  let bot1 = null;
  let bot2 = null;
  let placeSeq = 1;
  const removedTables = new Set();

  function lQuery(sql, params = []) {
    return sqlJson(loungeDb, sql, params);
  }

  function readPlayerStats(playerName) {
    const row = lQuery("SELECT * FROM lounge_stats WHERE player_name = ?", [playerName])[0];
    return {
      billiardsGames: Number(row?.billiards_games || 0),
      dartsGames: Number(row?.darts_games || 0),
      cointossGames: Number(row?.cointoss_games || 0),
      cointossWins: Number(row?.cointoss_wins || 0),
      chinchiroGames: Number(row?.chinchiro_games || 0),
      chinchiroWins: Number(row?.chinchiro_wins || 0),
    };
  }

  function pendingOpsCount() {
    return Number(lQuery("SELECT COUNT(*) AS c FROM lounge_pending_ops")[0]?.c ?? -1);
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
    await waitUntil(`${expectedLabel} item consumed`, () => countItem(bot, itemName) === 0, 8_000);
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
    await ctx.step("1. DB v2/WAL/synchronous=FULL/新テーブル・列検証 & アリーナ構築", async () => {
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
      const sync = Number(lQuery("PRAGMA synchronous")[0]?.synchronous ?? -1);
      if (sync !== 2) throw new Error(`expected SQLite synchronous=FULL(2), got ${sync}`);
      const integ = lQuery("PRAGMA integrity_check")[0];
      if (String(integ?.integrity_check || "").toLowerCase() !== "ok") {
        throw new Error(`integrity_check failed: ${JSON.stringify(integ)}`);
      }

      const tables = new Set(lQuery("SELECT name FROM sqlite_master WHERE type='table'").map((r) => r.name));
      for (const req of ["lounge_installations", "lounge_stats", "lounge_pending_ops", "lounge_wager_tx", "lounge_wager_legs", "lounge_claims"]) {
        if (!tables.has(req)) throw new Error(`missing SQLite table: ${req}`);
      }

      const statCols = new Set(lQuery("PRAGMA table_info(lounge_stats)").map((r) => r.name));
      for (const col of [
        "cointoss_games",
        "cointoss_wins",
        "cointoss_net_minor",
        "chinchiro_games",
        "chinchiro_wins",
        "chinchiro_net_minor",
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

      // Build clean isolated arena (floor + dart wall + sea lantern strip)
      await rcon(`forceload add ${AX - 4} ${AZ - 4} ${AX + 20} ${AZ + 16}`);
      await rcon(`fill ${AX - 3} ${AY - 2} ${AZ - 4} ${AX + 19} ${AY + 8} ${AZ + 14} minecraft:air`);
      await rcon(`fill ${AX - 2} ${AY - 1} ${AZ - 4} ${AX + 18} ${AY - 1} ${AZ + 13} minecraft:smooth_stone`);
      await rcon(`fill ${AX + 8} ${AY} ${AZ} ${AX + 12} ${AY + 4} ${AZ} minecraft:oak_planks`);
      await rcon(`fill ${AX + 1} ${AY - 1} ${AZ + 7} ${AX + 14} ${AY - 1} ${AZ + 7} minecraft:sea_lantern`);
      await rcon("time set day");

      bot1 = await ctx.bots.join(BOT1, 90_000);
      bot2 = await ctx.bots.join(BOT2, 90_000);
      await rcon(`op ${BOT1}`);
      await rcon(`deop ${BOT2}`);
      await rcon(`gamemode survival ${BOT1}`);
      await rcon(`gamemode survival ${BOT2}`);
      await rcon(`effect give ${BOT1} minecraft:resistance 600 4 true`);
      await rcon(`effect give ${BOT2} minecraft:resistance 600 4 true`);
      await rcon(`clear ${BOT1}`);
      await rcon(`clear ${BOT2}`);
      await rcon(`tp ${BOT1} ${AX + 3.5} ${AY} ${AZ + 7.2} 180 0`);
      await rcon(`tp ${BOT2} ${AX + 4.5} ${AY} ${AZ + 7.2} 180 0`);
      await ctx.sleep(1_200);

      return "WAL + user_version>=2 + synchronous=FULL(2) + integrity=ok, wager_tx/wager_legs/claims + cointoss/chinchiro cols present";
    }, 150_000);

    await ctx.step("2. 家具購入(4台・厳密減算)・実設置・非所有者保護", async () => {
      await ensureMinBalance(bot1, 65_000);
      await ensureMinBalance(bot2, 10_000);
      // B-238 fixture: lounge equipment needs the blocks (Tobii) trader unlocked.
      ctx.note("unlock blocks -> " + (await rcon(`fuguvillager unlock ${BOT1} blocks b238-live-test-fixture`)));

      const purchases = [
        { cmd: "billiards", msg: "ビリヤード台 を購入しました", item: "dark_oak_slab", debitMinor: 1_500_000 },
        { cmd: "darts", msg: "ダーツボード を購入しました", item: "target", debitMinor: 500_000 },
        { cmd: "poker", msg: "ポーカーテーブル を購入しました", item: "crimson_slab", debitMinor: 2_000_000 },
        { cmd: "roulette", msg: "ルーレットテーブル を購入しました", item: "mangrove_slab", debitMinor: 2_000_000 },
      ];
      for (const p of purchases) {
        const before = await balance(bot1);
        const buyMsg = await loungeBuy2Step(bot1, p.cmd, p.msg);
        ctx.note(buyMsg);
        await waitUntil(`${p.cmd} item received`, () => countItem(bot1, p.item) >= 1, 10_000);
        const after = await balance(bot1);
        const debit = Math.round((before - after) * 100);
        if (debit !== p.debitMinor) {
          throw new Error(`expected exact ${p.debitMinor} minor debit for ${p.cmd}, got ${debit}`);
        }
      }

      // Billiards (3x2) at AX+2
      await placeFloorTable({
        bot: bot1, tpPos: { x: AX + 3.5, y: AY, z: AZ + 7.2 },
        floorPos: { x: AX + 2, y: AY - 1, z: AZ + 4 },
        itemName: "dark_oak_slab", expectedLabel: "ビリヤード台",
      });
      // Poker (3x2) at AX+7
      await placeFloorTable({
        bot: bot1, tpPos: { x: AX + 7.5, y: AY, z: AZ + 7.2 },
        floorPos: { x: AX + 7, y: AY - 1, z: AZ + 4 },
        itemName: "crimson_slab", expectedLabel: "ポーカーテーブル",
      });
      // Roulette (3x2) at AX+12
      await placeFloorTable({
        bot: bot1, tpPos: { x: AX + 12.5, y: AY, z: AZ + 7.2 },
        floorPos: { x: AX + 12, y: AY - 1, z: AZ + 4 },
        itemName: "mangrove_slab", expectedLabel: "ルーレットテーブル",
      });
      // Darts on solid oak wall (AX+10, AY+1, AZ) SOUTH face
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
      ctx.note(strip(await dPlacedP));
      await waitUntil("darts item consumed", () => countItem(bot1, "target") === 0, 8_000);

      const dbInsts = lQuery(
        "SELECT id, type, x, y, z FROM lounge_installations WHERE x >= ? AND x <= ? AND z >= ? AND z <= ? ORDER BY type ASC",
        [AX - 2, AX + 18, AZ - 2, AZ + 13]
      );
      const types = new Set(dbInsts.map((r) => r.type));
      for (const req of ["BILLIARDS", "DARTS", "POKER_TABLE", "ROULETTE_TABLE"]) {
        if (!types.has(req)) throw new Error(`missing ${req} installation row: ${JSON.stringify(dbInsts)}`);
      }
      if (dbInsts.length !== 4) {
        throw new Error(`expected exactly 4 installations in arena, got ${dbInsts.length}: ${JSON.stringify(dbInsts)}`);
      }

      if (typeof ctx.shot === "function") {
        await rcon(`tp ${BOT1} ${AX + 6.5} ${AY + 1} ${AZ + 10.0} 180 8`);
        await ctx.sleep(600);
        await ctx.shot(bot1, "01-tables-placed");
      }

      // Non-owner protection: bot2 remove denied + protected floor break denied
      await rcon(`tp ${BOT2} ${AX + 3.5} ${AY} ${AZ + 6.8} 180 0`);
      await ctx.sleep(400);
      const denyRemove = await loungeCmd(bot2, "/lounge remove near", (t) => t.includes("所有者または管理者のみ回収できます"));
      ctx.note(`bot2 remove -> ${denyRemove}`);

      await rcon(`give ${BOT2} minecraft:netherite_pickaxe 1`);
      await rcon(`effect give ${BOT2} minecraft:haste 60 4 true`);
      await ctx.sleep(300);
      await rcon(`tp ${BOT2} ${AX + 3.5} ${AY} ${AZ + 6.4} 180 35`);
      await ctx.sleep(400);
      await equipHotbar(bot2, "netherite_pickaxe");
      const protFloor = await waitBlock(bot2, AX + 2, AY - 1, AZ + 4, "smooth_stone", 10_000);
      await bot2.lookAt(protFloor.position.offset(0.5, 1.0, 0.5), true).catch(() => {});
      const floorDenyP = ctx.bots.waitMessage(bot2, (l) => strip(l).includes("破壊できません"), 12_000);
      await bot2.dig(protFloor, true).catch(() => {});
      await floorDenyP;
      const floorStill = await rcon(`execute if block ${AX + 2} ${AY - 1} ${AZ + 4} minecraft:smooth_stone`);
      if (!passed(floorStill)) throw new Error(`protected floor broken: ${floorStill}`);

      return "bought+placed 4 tables (DB=4 rows), non-owner remove/break denied";
    }, 240_000);

    await ctx.step("3. [G8-M43-02] 賭けビリヤード直指定拒否+8m距離検証 (+100/-100保存)", async () => {
      await rcon(`tp ${BOT1} ${AX + 3.5} ${AY} ${AZ + 6.8} 180 0`);
      await rcon(`tp ${BOT2} ${AX + 4.5} ${AY} ${AZ + 6.8} 180 0`);
      await ctx.sleep(400);
      await ensureMinBalance(bot1, 5_000);
      await ensureMinBalance(bot2, 5_000);
      const b1Before = await balance(bot1);
      const b2Before = await balance(bot2);

      await loungeCmd(bot1, "/lounge play 9ball versus 100", (t) => t.includes("9ボール 対戦ロビーを開きました"));
      const matchStartP = ctx.bots.waitMessage(bot1, (l) => strip(l).includes("9ボール 対戦開始！"), 20_000);
      await loungeCmd(bot2, "/lounge join", (t) => t.includes("9ボール 対戦開始！"));
      await matchStartP;

      // OP direct specification in a wagered match must be rejected.
      const directDeny = await loungeCmd(bot1, "/lounge shoot 90 0", (t) => t.includes("直指定は管理者権限"));
      ctx.note(`direct-spec denied: ${directDeny}`);

      // 10m+ away: distance rejection.
      await rcon(`tp ${BOT1} ${AX + 14.5} ${AY} ${AZ + 6.8} 180 0`);
      await ctx.sleep(400);
      const farDeny = await loungeCmd(bot1, "/lounge shoot", (t) => t.includes("8m以内でしかショットできません"));
      ctx.note(`far denied: ${farDeny}`);

      // Back in range: no-argument gauge shot (start charging, then fire).
      await rcon(`tp ${BOT1} ${AX + 3.5} ${AY} ${AZ + 6.8} 180 0`);
      await ctx.sleep(400);
      const settleP = waitBilliardSettle(bot1, 25_000);
      await loungeCmd(bot1, "/lounge shoot", null);
      await ctx.sleep(600);
      await loungeCmd(bot1, "/lounge shoot", null);
      const settleMsg = await settleP;
      ctx.note(`break settle: ${settleMsg}`);

      if (!settleMsg.includes("勝者:")) {
        const winP = ctx.bots.waitMessage(bot1, (l) => strip(l).includes("勝者:") && strip(l).includes(BOT1), 15_000);
        await loungeCmd(bot2, "/lounge forfeit", (t) => t.includes("降参により勝利"));
        await winP;
      }
      await waitUntil("billiards wager settled +100/-100", async () => {
        const a1 = await balance(bot1);
        const a2 = await balance(bot2);
        return Math.round((a1 - b1Before) * 100) === 10_000 && Math.round((a2 - b2Before) * 100) === -10_000;
      }, 45_000, 1_000);
      await ctx.sleep(5_500);
      return "direct-spec + far shots rejected, gauge shot ok, +100/-100 conserved";
    }, 180_000);

    await ctx.step("4. [G8-M43-02] 賭けダーツ直指定拒否+8m距離検証 (+100/-100保存)", async () => {
      await rcon(`tp ${BOT1} ${AX + 10.5} ${AY} ${AZ + 3.4} 180 0`);
      await rcon(`tp ${BOT2} ${AX + 11.5} ${AY} ${AZ + 3.4} 180 0`);
      await ctx.sleep(400);
      const b1Before = await balance(bot1);
      const b2Before = await balance(bot2);

      await loungeCmd(bot1, "/lounge play 301 versus 100 straight", (t) => t.includes("ダーツロビーを作成:"));
      const dStartP = ctx.bots.waitMessage(bot1, (l) => strip(l).includes("ダーツ開始: 301"), 20_000);
      await loungeCmd(bot2, "/lounge join", (t) => t.includes("ダーツ開始: 301"));
      await dStartP;

      const directDeny = await loungeCmd(bot1, "/lounge throw 0 0", (t) => t.includes("直指定は管理者権限"));
      ctx.note(`direct-spec denied: ${directDeny}`);

      await rcon(`tp ${BOT1} ${AX + 10.5} ${AY} ${AZ + 12.5} 180 0`);
      await ctx.sleep(400);
      const farDeny = await loungeCmd(bot1, "/lounge throw", (t) => t.includes("8m以内でしか投げられません"));
      ctx.note(`far denied: ${farDeny}`);

      await rcon(`tp ${BOT1} ${AX + 10.5} ${AY} ${AZ + 3.4} 180 0`);
      await ctx.sleep(500);
      const hitP = ctx.bots.waitMessage(bot1, (l) => {
        const s = strip(l);
        return s.includes("インナーブル") || s.includes("シングル") || s.includes("トリプル")
          || s.includes("アウターブル") || s.includes("ミス") || s.includes("バスト");
      }, 15_000);
      await loungeCmd(bot1, "/lounge throw", null);
      await ctx.sleep(500);
      await loungeCmd(bot1, "/lounge throw", null);
      ctx.note(`dart hit: ${strip(await hitP)}`);

      const winP = ctx.bots.waitMessage(bot1, (l) => strip(l).includes("勝者:") && strip(l).includes(BOT1), 15_000);
      await loungeCmd(bot2, "/lounge forfeit", (t) => t.includes("棄権したため試合終了"));
      await winP;
      await waitUntil("darts wager settled +100/-100", async () => {
        const a1 = await balance(bot1);
        const a2 = await balance(bot2);
        return Math.round((a1 - b1Before) * 100) === 10_000 && Math.round((a2 - b2Before) * 100) === -10_000;
      }, 45_000, 1_000);
      await ctx.sleep(5_500);
      return "direct-spec + far throws rejected, no-arg throws ok, +100/-100 conserved";
    }, 180_000);

    await ctx.step("5. [G8-M43-01] チンチロ演出中切断でも確定精算・再接続で二重精算なし", async () => {
      await rcon(`tp ${BOT1} ${AX + 3.5} ${AY} ${AZ + 6.8} 180 0`);
      await rcon(`tp ${BOT2} ${AX + 4.5} ${AY} ${AZ + 6.8} 180 0`);
      await ctx.sleep(400);
      await ensureMinBalance(bot1, 5_000);
      await ensureMinBalance(bot2, 5_000);
      const b1Before = await balance(bot1);
      const b2Before = await balance(bot2);
      const stats1Before = readPlayerStats(BOT1);
      const stats2Before = readPlayerStats(BOT2);

      await loungeCmd(bot1, `/lounge chinchiro ${BOT2} 200`, (t) => t.includes("にチンチロ対戦を申し込みました"));
      const startP1 = ctx.bots.waitMessage(bot1, (l) => strip(l).includes("チンチロ対戦開始！"), 25_000);
      const startP2 = ctx.bots.waitMessage(bot2, (l) => strip(l).includes("チンチロ対戦開始！"), 25_000);
      await loungeCmd(bot2, `/lounge chinchiro accept ${BOT1}`, null);
      await Promise.all([startP1, startP2]);

      // Force-disconnect right after the animation starts; the recorded
      // Write-Ahead outcome must still settle server-side (never refunded).
      bot2.quit("b228a-chinchiro-disconnect");
      bot2 = null;
      await ctx.sleep(3_000);

      bot2 = await ctx.bots.join(BOT2, 60_000);
      await rcon(`tp ${BOT2} ${AX + 4.5} ${AY} ${AZ + 6.8} 180 0`);
      await ctx.sleep(600);

      let settled1 = null;
      let settled2 = null;
      await waitUntil("chinchiro recorded settlement completed", async () => {
        const a1 = await balance(bot1);
        const a2 = await balance(bot2);
        const d1 = Math.round((a1 - b1Before) * 100);
        const d2 = Math.round((a2 - b2Before) * 100);
        const allowed = new Set([0, 20_000, 40_000, 60_000, 100_000]);
        if (d1 + d2 === 0 && allowed.has(Math.abs(d1))) {
          settled1 = a1;
          settled2 = a2;
          return true;
        }
        return false;
      }, 90_000, 1_000);

      await waitUntil("chinchiro stats +1 for both", () => {
        const s1 = readPlayerStats(BOT1);
        const s2 = readPlayerStats(BOT2);
        return s1.chinchiroGames >= stats1Before.chinchiroGames + 1
          && s2.chinchiroGames >= stats2Before.chinchiroGames + 1;
      }, 20_000, 500);

      // No double settlement / no bogus refund after rejoin.
      await ctx.sleep(5_000);
      const again1 = await balance(bot1);
      const again2 = await balance(bot2);
      if (Math.round((again1 - settled1) * 100) !== 0 || Math.round((again2 - settled2) * 100) !== 0) {
        throw new Error(`balances moved after settlement: bot1 ${settled1}->${again1}, bot2 ${settled2}->${again2}`);
      }
      const pending = pendingOpsCount();
      if (pending !== 0) throw new Error(`expected lounge_pending_ops==0, got ${pending}`);

      return `disconnect settled by recorded outcome (d1=${Math.round((settled1 - b1Before) * 100)} minor), rejoin idempotent, pending_ops=0`;
    }, 240_000);

    await ctx.step("6. [G8-M43-12/13] コイントス完走 + /lounge stats 3行表示", async () => {
      await rcon(`tp ${BOT1} ${AX + 3.5} ${AY} ${AZ + 6.8} 180 0`);
      await rcon(`tp ${BOT2} ${AX + 4.5} ${AY} ${AZ + 6.8} 180 0`);
      await ctx.sleep(400);
      const b1Before = await balance(bot1);
      const b2Before = await balance(bot2);
      const ct1Before = readPlayerStats(BOT1);
      const ct2Before = readPlayerStats(BOT2);

      await loungeCmd(bot1, `/lounge cointoss ${BOT2} 100`, (t) => t.includes("にコイントス挑戦状を送信しました"));
      const startP1 = ctx.bots.waitMessage(bot1, (l) => strip(l).includes("コイントス開始！"), 25_000);
      const startP2 = ctx.bots.waitMessage(bot2, (l) => strip(l).includes("コイントス開始！"), 25_000);
      await loungeCmd(bot2, `/lounge cointoss accept ${BOT1}`, null);
      await Promise.all([startP1, startP2]);

      const finishMsg = strip(await ctx.bots.waitMessage(bot1, (l) => strip(l).includes("決着！"), 30_000));
      ctx.note(`cointoss finish: ${finishMsg}`);
      // Coin toss is a 50/50 random finish: derive the winner from the message.
      const bot1Won = finishMsg.includes(`${BOT1} の勝利`) || finishMsg.includes(`勝者: ${BOT1}`);
      const bot2Won = finishMsg.includes(`${BOT2} の勝利`) || finishMsg.includes(`勝者: ${BOT2}`);
      if (bot1Won === bot2Won) {
        throw new Error(`could not determine cointoss winner from: ${finishMsg}`);
      }
      const expectedD1 = bot1Won ? 10_000 : -10_000;
      const expectedD2 = -expectedD1;

      await waitUntil("cointoss wager settled winner+100/loser-100", async () => {
        const a1 = await balance(bot1);
        const a2 = await balance(bot2);
        const d1 = Math.round((a1 - b1Before) * 100);
        const d2 = Math.round((a2 - b2Before) * 100);
        return d1 === expectedD1 && d2 === expectedD2 && d1 + d2 === 0;
      }, 45_000, 1_000);

      await waitUntil("cointoss stats +1 for both", () => {
        const s1 = readPlayerStats(BOT1);
        const s2 = readPlayerStats(BOT2);
        return s1.cointossGames >= ct1Before.cointossGames + 1
          && s2.cointossGames >= ct2Before.cointossGames + 1;
      }, 20_000, 500);

      // /lounge stats must print cointoss / chinchiro / blackjack lines.
      const lineP = (label) => ctx.bots.waitMessage(bot1, (l) => strip(l).includes(label), 20_000);
      const pCt = lineP("コイントス:");
      const pCh = lineP("チンチロ:");
      const pBj = lineP("ブラックジャック:");
      await loungeCmd(bot1, "/lounge stats", null);
      const [ctLine, chLine, bjLine] = await Promise.all([pCt, pCh, pBj]);
      ctx.note(`stats lines: ${strip(ctLine)} | ${strip(chLine)} | ${strip(bjLine)}`);

      return `cointoss winner=${bot1Won ? BOT1 : BOT2} +100/-100 conserved, cointoss_games+1, stats 3 lines shown`;
    }, 180_000);

    await ctx.step("7. [G8-M43-09] ルーレット遠隔拒否 + 12m離脱で自動退席", async () => {
      // 15m away: remote roulette command rejected.
      await rcon(`tp ${BOT2} ${AX + 2.5} ${AY} ${AZ + 13.5} 180 0`);
      await ctx.sleep(400);
      const farDeny = await loungeCmd(bot2, "/lounge roulette", (t) => t.includes("近くにルーレットテーブルがありません"));
      ctx.note(`far roulette denied: ${farDeny}`);

      // Seat without betting, then move 15m away -> auto-unseat.
      await rcon(`tp ${BOT2} ${AX + 12.5} ${AY} ${AZ + 7.2} 180 0`);
      await ctx.sleep(400);
      await loungeCmd(bot2, "/lounge roulette join", null);
      await ctx.sleep(800);
      await rcon(`tp ${BOT2} ${AX + 2.5} ${AY} ${AZ + 13.5} 180 0`);
      await ctx.sleep(6_000);

      // Owner can now remove the table (proof the seat was auto-unseated).
      await rcon(`tp ${BOT1} ${AX + 12.5} ${AY} ${AZ + 7.2} 180 0`);
      await ctx.sleep(400);
      const remR = await loungeCmd(
        bot1,
        "/lounge remove near",
        (t) => t.includes("ルーレットテーブル") && t.includes("を撤去しました")
      );
      ctx.note(remR);
      removedTables.add("ROULETTE_TABLE");
      await waitUntil("roulette item returned", () => countItem(bot1, "mangrove_slab") >= 1, 8_000);

      return "far roulette rejected, auto-unseated after 15m move, owner removal succeeded";
    }, 120_000);

    await ctx.step("8. [G8-M43-06] ポーカー HAND_OVER 個人キャッシュアウト (ゼロサム保存)", async () => {
      await rcon(`tp ${BOT1} ${AX + 7.5} ${AY} ${AZ + 6.8} 180 0`);
      await rcon(`tp ${BOT2} ${AX + 8.5} ${AY} ${AZ + 6.8} 180 0`);
      await ctx.sleep(400);
      const b1Before = await balance(bot1);
      const b2Before = await balance(bot2);

      await loungeCmd(bot1, "/lounge play poker versus 500", (t) => t.includes("テキサスホールデム ロビーを開きました"));
      const startP1 = ctx.bots.waitMessage(bot1, (l) => strip(l).includes("テキサスホールデム を開始しました！"), 25_000);
      const startP2 = ctx.bots.waitMessage(bot2, (l) => strip(l).includes("テキサスホールデム を開始しました！"), 25_000);
      await loungeCmd(bot2, "/lounge join", null);
      await Promise.all([startP1, startP2]);

      const finishP = (async () => {
        try {
          return await ctx.bots.waitMessage(bot2, (l) => strip(l).includes("決着！"), 120_000);
        } catch {
          return "";
        }
      })();
      // Drive the hand to HAND_OVER fast: the acting side folds immediately
      // (SB/BB already moved chips, so stacks differ). Fall back to
      // check/call driving. Wrong-turn/wrong-action attempts are harmless
      // no-ops, so blast both bots every iteration and retry the cash-out.
      // In 2-player games bot1's cash-out ends the match at once, so the
      // reply is the finishMatch announcement rather than a cash-out notice.
      let cashedOut = false;
      let alreadyFinished = false;
      for (let i = 0; i < 60 && !cashedOut; i++) {
        await loungeCmd(bot1, "/lounge poker fold", null);
        await loungeCmd(bot2, "/lounge poker fold", null);
        await loungeCmd(bot1, "/lounge poker check", null);
        await loungeCmd(bot2, "/lounge poker check", null);
        await loungeCmd(bot1, "/lounge poker call", null);
        await loungeCmd(bot2, "/lounge poker call", null);
        try {
          const m = await loungeCmd(
            bot1,
            "/lounge poker cashout",
            (t) =>
              t.includes("キャッシュアウトしました") ||
              t.includes("キャッシュアウトで試合終了") ||
              (t.includes("テキサスホールデム") && t.includes("決着！")),
            1_200
          );
          ctx.note(`cashout: ${m}`);
          cashedOut = true;
          alreadyFinished = m.includes("決着！");
        } catch {
          // Not HAND_OVER yet (or the hand already advanced) - keep driving.
        }
      }
      if (!cashedOut) {
        throw new Error("personal cashout never succeeded during any HAND_OVER window");
      }
      if (!alreadyFinished) {
        ctx.note(`poker finish: ${strip(await finishP)}`);
      } else {
        ctx.note("poker finish already consumed by the cashout reply; not awaiting finishP");
      }

      await waitUntil("poker cashout zero-sum settled (nonzero proportional share)", async () => {
        const a1 = await balance(bot1);
        const a2 = await balance(bot2);
        const d1 = Math.round((a1 - b1Before) * 100);
        const d2 = Math.round((a2 - b2Before) * 100);
        return d1 + d2 === 0 && Math.abs(d1) > 0 && Math.abs(d1) <= 50_000;
      }, 60_000, 1_000);
      await ctx.sleep(5_500);

      return "HAND_OVER personal cashout succeeded, nonzero proportional share conserved (delta1+delta2===0)";
    }, 240_000);

    await ctx.step("9. クリーン後始末 (全卓回収・DB0・pending0・エンティティ0)", async () => {
      const removals = [
        { type: "BILLIARDS", label: "ビリヤード台", item: "dark_oak_slab", tp: `${AX + 3.5} ${AY} ${AZ + 6.8}` },
        { type: "DARTS", label: "ダーツボード", item: "target", tp: `${AX + 10.5} ${AY} ${AZ + 3.4}` },
        { type: "POKER_TABLE", label: "ポーカーテーブル", item: "crimson_slab", tp: `${AX + 7.5} ${AY} ${AZ + 6.8}` },
        { type: "ROULETTE_TABLE", label: "ルーレットテーブル", item: "mangrove_slab", tp: `${AX + 12.5} ${AY} ${AZ + 7.2}` },
      ];
      for (const r of removals) {
        if (removedTables.has(r.type)) continue;
        await rcon(`tp ${BOT1} ${r.tp} 180 0`);
        await ctx.sleep(400);
        const rem = await loungeCmd(
          bot1,
          "/lounge remove near",
          (t) => t.includes(r.label) && t.includes("を撤去しました")
        );
        ctx.note(rem);
        removedTables.add(r.type);
        await waitUntil(`${r.label} item returned`, () => countItem(bot1, r.item) >= 1, 8_000);
      }

      const leftDb = lQuery(
        "SELECT id FROM lounge_installations WHERE x >= ? AND x <= ? AND z >= ? AND z <= ?",
        [AX - 2, AX + 18, AZ - 2, AZ + 13]
      );
      if (leftDb.length !== 0) {
        throw new Error(`expected 0 installations after pickup, got ${JSON.stringify(leftDb)}`);
      }
      const pending = pendingOpsCount();
      if (pending !== 0) throw new Error(`expected lounge_pending_ops==0, got ${pending}`);

      const remItem = await countArenaEntities("item_display");
      const remText = await countArenaEntities("text_display");
      const remInter = await countArenaEntities("interaction");
      if (remItem !== 0 || remText !== 0 || remInter !== 0) {
        throw new Error(`orphan lounge entities remained: item=${remItem} text=${remText} inter=${remInter}`);
      }

      return "all tables removed, DB=0, pending_ops=0, entities=0";
    }, 120_000);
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
      await rcon(`fill ${AX - 3} ${AY - 2} ${AZ - 4} ${AX + 19} ${AY + 8} ${AZ + 14} minecraft:air`).catch(() => {});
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
