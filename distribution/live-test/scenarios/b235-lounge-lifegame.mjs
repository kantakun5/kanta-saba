// B-235 FuguLounge 3D Fugu Life Boardgame comprehensive 2-Bot live verification:
// 1. DB v3 / WAL / synchronous=FULL / lifegame_* stats columns + isolated arena setup
// 2. Public /lounge buy lifegame lock (0 debit, 0 claims) + RCON admin give (3x) + real 3x2 placement (2 OK, 3rd rejected at cap 2) + non-owner protection
// 3. 2-Human + Steady AI Bot Short-36 Light (±1,000C) full playthrough to SETTLEMENT + zero-sum cap conservation + stats & ranking
// 4. Mid-match /lounge lifegame forfeit early settlement (remaining 1 human fixed snapshot, zero-sum conserved, pending_ops=0)
// 5. >8m remote /lounge lifegame join distance rejection
// 6. Clean pickup: 0 installations, 0 pending ops, 0 orphan lounge entities

import { spawnSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";

export const budgetMs = 10 * 60 * 1000;

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const FUGU_BALANCE_GAP_MS = 11_000;
const LOUNGE_CMD_GAP_MS = 1_150;
const LIGHT_CAP_MINOR = 100_000; // ±1,000 C (1 C = 100 minor)

const AX = 10700;
const AY = 150;
const AZ = 10700;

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
  const py = path.join(os.tmpdir(), `fugu-b235-sql-${process.pid}.py`);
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

function countItem(bot, name) {
  return bot.inventory
    .items()
    .filter((i) => i && i.name === name)
    .reduce((sum, i) => sum + i.count, 0);
}

function isLifeGameRow(row) {
  const t = String(row?.type || "");
  return t.toUpperCase() === "LIFE_GAME_TABLE" || t.toLowerCase() === "life_game_table";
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

  function lQuery(sql, params = []) {
    return sqlJson(loungeDb, sql, params);
  }

  function readLifeStats(playerName) {
    const row = lQuery("SELECT * FROM lounge_stats WHERE player_name = ?", [playerName])[0];
    return {
      games: Number(row?.lifegame_games || 0),
      wins: Number(row?.lifegame_wins || 0),
      bestAsset: Number(row?.lifegame_best_asset ?? row?.lifegame_best_assets ?? 0),
      netMinor: Number(row?.lifegame_net_minor || 0),
    };
  }

  function pendingOpsCount() {
    return Number(lQuery("SELECT COUNT(*) AS c FROM lounge_pending_ops")[0]?.c ?? -1);
  }

  function claimsCount() {
    return Number(lQuery("SELECT COUNT(*) AS c FROM lounge_claims")[0]?.c ?? -1);
  }

  function arenaLifeTables() {
    const rows = lQuery(
      "SELECT id, type, x, y, z FROM lounge_installations WHERE x >= ? AND x <= ? AND z >= ? AND z <= ?",
      [AX - 4, AX + 26, AZ - 4, AZ + 20]
    );
    return rows.filter(isLifeGameRow);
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

  async function collectChatBurst(bot, commandText, settleMs = 700) {
    const lines = [];
    const onMsg = (msg) => {
      const s = strip(msg);
      if (s) lines.push(s);
    };
    bot.on("messagestr", onMsg);
    try {
      await loungeCmd(bot, commandText, null);
      await ctx.sleep(settleMs);
    } finally {
      bot.removeListener("messagestr", onMsg);
    }
    return lines;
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

  async function countArenaEntities(type, x = AX - 2, y = AY - 2, z = AZ - 2, dx = 28, dy = 12, dz = 22) {
    const raw = await rcon(
      `execute if entity @e[type=minecraft:${type},x=${x},y=${y},z=${z},dx=${dx},dy=${dy},dz=${dz}]`
    );
    return parseEntityCount(raw);
  }

  async function countArenaLoungeEntities(type, x = AX - 2, y = AY - 2, z = AZ - 2, dx = 28, dy = 12, dz = 22) {
    const raw = await rcon(
      `execute if entity @e[type=minecraft:${type},x=${x},y=${y},z=${z},dx=${dx},dy=${dy},dz=${dz},nbt={BukkitValues:{"fugu_lounge:entity_marker":1b}}]`
    );
    return parseEntityCount(raw);
  }

  async function giveLifeGameTable(playerName) {
    let out = await rcon(`lounge admin give ${playerName} lifegame`);
    if (!out.includes("付与しました")) {
      const alt = await rcon(`lounge admin give lifegame ${playerName}`);
      if (!alt.includes("付与しました")) {
        throw new Error(`lounge admin give failed: ${out} / ${alt}`);
      }
      out = alt;
    }
    return out;
  }

  async function attemptPlaceFloorTable({ bot, tpPos, floorPos, itemName, expectMatcher }) {
    await rcon(`tp ${bot.username} ${tpPos.x} ${tpPos.y} ${tpPos.z} 180 25`);
    const floorBlock = await waitBlock(bot, floorPos.x, floorPos.y, floorPos.z, "smooth_stone", 10_000);
    await equipHotbar(bot, itemName);
    await bot.lookAt(floorBlock.position.offset(0.5, 1.0, 0.5), true);
    await ctx.sleep(250);
    const msgP = ctx.bots.waitMessage(bot, (l) => expectMatcher(strip(l)), 15_000);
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
    return strip(await msgP);
  }

  async function placeLifeGameTable(tpPos, floorPos) {
    const beforeCount = countItem(bot1, "polished_blackstone_slab");
    const msg = await attemptPlaceFloorTable({
      bot: bot1,
      tpPos,
      floorPos,
      itemName: "polished_blackstone_slab",
      expectMatcher: (s) => /フグ人生ゲーム/.test(s) && /を設置しました/.test(s),
    });
    ctx.note(msg);
    await waitUntil(
      "lifegame item consumed",
      () => countItem(bot1, "polished_blackstone_slab") === beforeCount - 1,
      8_000
    );
  }

  function parseStatusSnapshot(lines) {
    const joined = lines.join("\n");
    const settled =
      /\bSETTLEMENT\b|\bSETTLED\b|決着！|全員棄権|最終決算|対局終了/.test(joined);
    const phaseMatch = joined.match(
      /\b(LOBBY|TURN_READY|SPINNING|MOVING|BRANCH_CHOICE|CAREER_CHOICE|OPTION_CHOICE|PARTY_MINIGAME|SETTLEMENT)\b/
    );
    const phase = phaseMatch ? phaseMatch[1] : "";
    let activeActor = null;
    const turnLine = lines.find((l) => /手番|ターン/.test(l));
    if (turnLine) {
      if (turnLine.includes(BOT1)) activeActor = BOT1;
      else if (turnLine.includes(BOT2)) activeActor = BOT2;
      else if (/Bot-/i.test(turnLine)) activeActor = "BOT";
    }
    return { joined, settled, phase, activeActor };
  }

  async function driveLifeGameToSettlement(stats1Before, stats2Before, timeoutMs = 210_000) {
    let settledByChat = false;
    const finishedBots = new Set();
    const predictedBots = new Set();

    const attachObserver = (bot) => {
      const onMsg = (raw) => {
        const s = strip(raw);
        if (/決着！|全員棄権|最終決算|Fugu Coin.*精算完了|\bSETTLEMENT\b/.test(s)) {
          settledByChat = true;
        }
        if (s.includes("ゴール！") || /ゴールしました/.test(s)) {
          if (s.includes(BOT1)) finishedBots.add(BOT1);
          if (s.includes(BOT2)) finishedBots.add(BOT2);
        }
      };
      bot.on("messagestr", onMsg);
      return () => bot.removeListener("messagestr", onMsg);
    };

    const detach1 = attachObserver(bot1);
    const detach2 = attachObserver(bot2);
    const deadline = Date.now() + timeoutMs;
    let lastActionKey = "";
    let pollIndex = 0;

    try {
      while (Date.now() < deadline) {
        const s1 = readLifeStats(BOT1);
        const s2 = readLifeStats(BOT2);
        if (s1.games > stats1Before.games && s2.games > stats2Before.games) {
          return;
        }
        if (settledByChat) {
          await ctx.sleep(600);
          continue;
        }

        const statusBot = pollIndex++ % 2 === 0 ? bot1 : bot2;
        const statusLines = await collectChatBurst(statusBot, "/lounge lifegame status", 450);
        if (statusLines.length === 0) {
          await ctx.sleep(800);
          continue;
        }
        const snap = parseStatusSnapshot(statusLines);
        if (snap.settled) {
          settledByChat = true;
          await ctx.sleep(600);
          continue;
        }

        for (const [b, name] of [[bot1, BOT1], [bot2, BOT2]]) {
          const lineForBot = statusLines.find((l) => l.includes(name)) || "";
          if (/ゴール|FINISHED|着/.test(lineForBot)) {
            finishedBots.add(name);
          }
          if (finishedBots.has(name) && !predictedBots.has(name)) {
            predictedBots.add(name);
            await loungeCmd(b, "/lounge lifegame predict high", null).catch(() => {});
          }
        }

        if (snap.phase === "SPINNING" || snap.phase === "MOVING") {
          await ctx.sleep(1_200);
          continue;
        }
        if (snap.activeActor === "BOT") {
          await ctx.sleep(1_000);
          continue;
        }

        const targetBots =
          snap.activeActor === BOT1
            ? [bot1]
            : snap.activeActor === BOT2
            ? [bot2]
            : statusBot === bot1
            ? [bot2, bot1]
            : [bot1, bot2];

        for (const tb of targetBots) {
          if (snap.phase === "TURN_READY") {
            await loungeCmd(tb, "/lounge lifegame spin", null);
          } else if (snap.phase === "BRANCH_CHOICE") {
            await loungeCmd(tb, "/lounge lifegame branch 0", null);
          } else if (
            snap.phase === "CAREER_CHOICE" ||
            snap.phase === "OPTION_CHOICE" ||
            snap.phase === "PARTY_MINIGAME"
          ) {
            await loungeCmd(tb, "/lounge lifegame option 0", null);
          } else if (snap.phase === "LOBBY") {
            // Post-settlement reset or waiting for lock completion
            await ctx.sleep(400);
          } else {
            // Fallback if status format is purely Japanese without enum tokens
            const key = `${tb.username}:${snap.joined.slice(0, 80)}`;
            if (key !== lastActionKey) {
              lastActionKey = key;
            }
            await loungeCmd(tb, "/lounge lifegame spin", null);
            await loungeCmd(tb, "/lounge lifegame branch 0", null);
            await loungeCmd(tb, "/lounge lifegame option 0", null);
          }
        }
        await ctx.sleep(500);
      }
      throw new Error("timeout waiting for lifegame match settlement");
    } finally {
      detach1();
      detach2();
    }
  }

  try {
    await ctx.step("1. DB v3 スキーマ＆アリーナ構築", async () => {
      if (!fs.existsSync(loungeDb)) {
        throw new Error(`missing lounge.db at ${loungeDb}`);
      }
      const adminListOut = await rcon("lounge admin list");
      if (!adminListOut.includes("登録済みラウンジ家具")) {
        throw new Error(`FuguLounge command not loaded cleanly: ${adminListOut}`);
      }

      const jm = String(lQuery("PRAGMA journal_mode")[0]?.journal_mode || "").toLowerCase();
      if (jm !== "wal") throw new Error(`expected SQLite journal_mode=wal, got ${jm}`);
      const sync = Number(lQuery("PRAGMA synchronous")[0]?.synchronous ?? -1);
      if (sync !== 2) throw new Error(`expected SQLite synchronous=FULL(2), got ${sync}`);
      const uv = Number(lQuery("PRAGMA user_version")[0]?.user_version || 0);
      if (uv < 3) throw new Error(`expected SQLite user_version>=3, got ${uv}`);
      const integ = lQuery("PRAGMA integrity_check")[0];
      if (String(integ?.integrity_check || "").toLowerCase() !== "ok") {
        throw new Error(`integrity_check failed: ${JSON.stringify(integ)}`);
      }

      const tables = new Set(lQuery("SELECT name FROM sqlite_master WHERE type='table'").map((r) => r.name));
      for (const req of [
        "lounge_installations",
        "lounge_stats",
        "lounge_pending_ops",
        "lounge_wager_tx",
        "lounge_wager_legs",
        "lounge_claims",
      ]) {
        if (!tables.has(req)) throw new Error(`missing SQLite table: ${req}`);
      }

      const statCols = new Set(lQuery("PRAGMA table_info(lounge_stats)").map((r) => r.name));
      if (!statCols.has("lifegame_games")) throw new Error("missing lounge_stats column: lifegame_games");
      if (!statCols.has("lifegame_wins")) throw new Error("missing lounge_stats column: lifegame_wins");
      if (!statCols.has("lifegame_best_asset") && !statCols.has("lifegame_best_assets")) {
        throw new Error("missing lounge_stats column: lifegame_best_asset");
      }
      if (!statCols.has("lifegame_net_minor")) throw new Error("missing lounge_stats column: lifegame_net_minor");

      // Clean any pre-existing arena installations
      const existing = lQuery(
        "SELECT id FROM lounge_installations WHERE x >= ? AND x <= ? AND z >= ? AND z <= ?",
        [AX - 4, AX + 26, AZ - 4, AZ + 20]
      );
      for (const row of existing) {
        await rcon(`lounge admin remove ${row.id}`);
      }

      // Build isolated arena floor + lighting
      await rcon(`forceload add ${AX - 4} ${AZ - 4} ${AX + 26} ${AZ + 20}`);
      await rcon(`fill ${AX - 4} ${AY - 2} ${AZ - 4} ${AX + 26} ${AY + 8} ${AZ + 20} minecraft:air`);
      await rcon(`fill ${AX - 3} ${AY - 1} ${AZ - 3} ${AX + 25} ${AY - 1} ${AZ + 19} minecraft:smooth_stone`);
      await rcon(`fill ${AX} ${AY - 1} ${AZ + 6} ${AX + 16} ${AY - 1} ${AZ + 6} minecraft:sea_lantern`);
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
      await rcon(`tp ${BOT1} ${AX + 2.5} ${AY} ${AZ + 6.8} 180 0`);
      await rcon(`tp ${BOT2} ${AX + 3.5} ${AY} ${AZ + 6.8} 180 0`);
      await ctx.sleep(1_000);

      await ensureMinBalance(bot1, 25_000);
      await ensureMinBalance(bot2, 10_000);

      return "WAL + synchronous=FULL(2) + user_version>=3 + lifegame_* cols verified, bots seeded";
    }, 150_000);

    await ctx.step("2. 一般購入非公開ロック・試遊付与3個・3x2実設置(2台OK/3台目拒否)・非所有者保護", async () => {
      const balBefore = await balance(bot1);
      const claimsBefore = claimsCount();

      const buyLockMsg = await loungeCmd(
        bot1,
        "/lounge buy lifegame",
        (t) => /トビ|準備中|試遊|非公開|利用でき|購入できません|ロック/.test(t)
      );
      ctx.note(`public buy locked: ${buyLockMsg}`);
      await ctx.sleep(1_200);

      if (countItem(bot1, "polished_blackstone_slab") !== 0) {
        throw new Error("non-OP /lounge buy lifegame unexpectedly granted item");
      }
      const balAfter = await balance(bot1);
      if (Math.round((balAfter - balBefore) * 100) !== 0) {
        throw new Error(`locked /lounge buy lifegame changed balance: ${balBefore} -> ${balAfter}`);
      }
      const claimsAfter = claimsCount();
      if (claimsAfter !== claimsBefore) {
        throw new Error(`locked /lounge buy lifegame changed lounge_claims: ${claimsBefore} -> ${claimsAfter}`);
      }

      // Give 3 trial tables via RCON
      for (let i = 0; i < 3; i++) {
        const giveOut = await giveLifeGameTable(BOT1);
        ctx.note(`admin give #${i + 1}: ${giveOut}`);
      }
      await waitUntil(
        "3 lifegame trial items received",
        () => countItem(bot1, "polished_blackstone_slab") === 3,
        10_000
      );

      // Place 2 tables (3x2)
      await placeLifeGameTable({ x: AX + 2.5, y: AY, z: AZ + 6.8 }, { x: AX + 2, y: AY - 1, z: AZ + 3 });
      await placeLifeGameTable({ x: AX + 8.5, y: AY, z: AZ + 6.8 }, { x: AX + 8, y: AY - 1, z: AZ + 3 });

      const twoTables = arenaLifeTables();
      if (twoTables.length !== 2) {
        throw new Error(`expected 2 life_game_table rows in DB, got ${twoTables.length}: ${JSON.stringify(twoTables)}`);
      }

      // 3rd placement must be rejected at limit 2
      const limitDenyMsg = await attemptPlaceFloorTable({
        bot: bot1,
        tpPos: { x: AX + 14.5, y: AY, z: AZ + 6.8 },
        floorPos: { x: AX + 14, y: AY - 1, z: AZ + 3 },
        itemName: "polished_blackstone_slab",
        expectMatcher: (s) => /設置上限/.test(s) && /2/.test(s),
      });
      ctx.note(`3rd table rejected: ${limitDenyMsg}`);
      await ctx.sleep(800);
      if (countItem(bot1, "polished_blackstone_slab") !== 1) {
        throw new Error(`3rd rejected placement consumed item: count=${countItem(bot1, "polished_blackstone_slab")}`);
      }
      if (arenaLifeTables().length !== 2) {
        throw new Error("DB installation count changed after rejected 3rd placement");
      }

      // Non-owner bot2 removal rejected near Table 2
      await rcon(`tp ${BOT2} ${AX + 8.5} ${AY} ${AZ + 6.8} 180 0`);
      await ctx.sleep(400);
      const nonOwnerDeny = await loungeCmd(
        bot2,
        "/lounge remove near",
        (t) => /所有者または管理者のみ回収できます/.test(t)
      );
      ctx.note(`non-owner remove denied: ${nonOwnerDeny}`);

      // Owner bot1 removes Table 2, leaving Table 1 for matches
      await rcon(`tp ${BOT1} ${AX + 8.5} ${AY} ${AZ + 6.8} 180 0`);
      await ctx.sleep(400);
      const rem2 = await loungeCmd(
        bot1,
        "/lounge remove near",
        (t) => /フグ人生ゲーム/.test(t) && /を撤去しました/.test(t)
      );
      ctx.note(`removed table 2: ${rem2}`);
      await waitUntil(
        "table 2 item returned (total 2)",
        () => countItem(bot1, "polished_blackstone_slab") === 2,
        8_000
      );
      const leftTables = arenaLifeTables();
      if (leftTables.length !== 1) {
        throw new Error(`expected 1 life_game_table remaining, got ${leftTables.length}`);
      }

      // Positive check: tagged selector works and Table 1's 3D visuals exist.
      const loungeItemAfterTable2Removal = await countArenaLoungeEntities("item_display");
      const loungeTextAfterTable2Removal = await countArenaLoungeEntities("text_display");
      const loungeInterAfterTable2Removal = await countArenaLoungeEntities("interaction");
      ctx.note(
        `lounge entities after table 2 removal (Table 1 only): item_display=${loungeItemAfterTable2Removal} text_display=${loungeTextAfterTable2Removal} interaction=${loungeInterAfterTable2Removal}`
      );
      if (loungeItemAfterTable2Removal < 5) {
        throw new Error(
          `expected >=5 tagged item_display for Table 1, got ${loungeItemAfterTable2Removal}`
        );
      }
      if (loungeTextAfterTable2Removal < 1) {
        throw new Error(
          `expected >=1 tagged text_display for Table 1, got ${loungeTextAfterTable2Removal}`
        );
      }
      if (loungeInterAfterTable2Removal !== 3) {
        throw new Error(
          `expected exactly 3 tagged interaction entities for Table 1, got ${loungeInterAfterTable2Removal}`
        );
      }

      return "buy lock verified (0 debit/0 claims), 2 placed + 3rd rejected at cap 2, non-owner denied, 1 table kept";
    }, 240_000);

    await ctx.step("3. 2人人間+AI Bot混在・ライト(±1,000C)ショート完走・ゼロサム精算・stats/ranking", async () => {
      await rcon(`tp ${BOT1} ${AX + 2.5} ${AY} ${AZ + 6.8} 180 0`);
      await rcon(`tp ${BOT2} ${AX + 3.5} ${AY} ${AZ + 6.8} 180 0`);
      await ctx.sleep(400);

      await ensureMinBalance(bot1, 5_000);
      await ensureMinBalance(bot2, 5_000);
      const b1Before = await balance(bot1);
      const b2Before = await balance(bot2);
      const stats1Before = readLifeStats(BOT1);
      const stats2Before = readLifeStats(BOT2);

      await loungeCmd(bot1, "/lounge lifegame join", (t) => /着席|参加|席/.test(t));
      await loungeCmd(bot1, "/lounge lifegame course short", (t) => /ショート|コース/.test(t));
      await loungeCmd(bot1, "/lounge lifegame rate light", (t) => /ライト|レート/.test(t));
      await loungeCmd(bot1, "/lounge lifegame addbot steady", (t) => /Bot|ボット|堅実/.test(t));
      await loungeCmd(bot1, "/lounge lifegame ready", (t) => /準備完了/.test(t));

      await loungeCmd(bot2, "/lounge lifegame join", (t) => /着席|参加|席/.test(t));

      // Verify bot1's ready state was auto-reset when bot2 joined:
      // 1) inspect status lines, 2) ready only bot2 and confirm /start is rejected until bot1 re-readies.
      const statusAfterJoin = await collectChatBurst(bot1, "/lounge lifegame status", 650);
      ctx.note(`status after bot2 join: ${statusAfterJoin.join(" | ")}`);
      await loungeCmd(bot2, "/lounge lifegame ready", (t) => /準備完了/.test(t));
      const notAllReadyMsg = await loungeCmd(
        bot1,
        "/lounge lifegame start",
        (t) => /全員が準備完了になる必要があります|準備完了/.test(t)
      );
      ctx.note(`auto-reset ready verified: ${notAllReadyMsg}`);

      await loungeCmd(bot1, "/lounge lifegame ready", (t) => /準備完了/.test(t));
      await loungeCmd(bot1, "/lounge lifegame fastbot", (t) => /倍速|fastbot|高速/i.test(t));
      await loungeCmd(bot1, "/lounge lifegame start", (t) => /仮押さえ|スタート|開始/.test(t));

      await waitUntil("match entered active play", async () => {
        const lines = await collectChatBurst(bot1, "/lounge lifegame status", 500);
        const snap = parseStatusSnapshot(lines);
        return snap.phase !== "" && snap.phase !== "LOBBY";
      }, 25_000, 300);

      // Owner removal during active match must be rejected
      const activeRemDeny = await loungeCmd(
        bot1,
        "/lounge remove near",
        (t) => /試合中|対局中|ロビー待機中|回収できません/.test(t)
      );
      ctx.note(`mid-match remove denied: ${activeRemDeny}`);

      // Auto-drive turns to SETTLEMENT
      await driveLifeGameToSettlement(stats1Before, stats2Before, 240_000);

      let d1Minor = 0;
      let d2Minor = 0;
      await waitUntil("lifegame light rate zero-sum settlement conserved", async () => {
        const a1 = await balance(bot1);
        const a2 = await balance(bot2);
        d1Minor = Math.round((a1 - b1Before) * 100);
        d2Minor = Math.round((a2 - b2Before) * 100);
        const s1 = readLifeStats(BOT1);
        const s2 = readLifeStats(BOT2);
        return (
          s1.games >= stats1Before.games + 1 &&
          s2.games >= stats2Before.games + 1 &&
          pendingOpsCount() === 0 &&
          d1Minor + d2Minor === 0 &&
          Math.abs(d1Minor) <= LIGHT_CAP_MINOR
        );
      }, 60_000, 1_000);
      ctx.note(`match 1 settled: d1=${d1Minor} minor, d2=${d2Minor} minor`);

      // Verify /lounge stats and /lounge ranking lifegame
      const statsLines = await collectChatBurst(bot1, "/lounge stats", 900);
      if (!statsLines.some((l) => /人生ゲーム|lifegame/i.test(l))) {
        throw new Error(`missing lifegame line in /lounge stats: ${statsLines.join(" | ")}`);
      }
      const rankLines = await collectChatBurst(bot1, "/lounge ranking lifegame", 900);
      if (
        !rankLines.some((l) => /人生ゲーム|TOP/i.test(l)) ||
        !rankLines.some((l) => l.includes(BOT1) || l.includes(BOT2))
      ) {
        throw new Error(`unexpected /lounge ranking lifegame output: ${rankLines.join(" | ")}`);
      }

      return `short+steadybot+light settled: d1=${d1Minor}, d2=${d2Minor} minor (zero-sum, <=1000C), stats+ranking ok`;
    }, 300_000);

    await ctx.step("4. 確定対局中の途中棄権 (残存1人固定スナップショット早期決着 & ゼロサム保存)", async () => {
      await ctx.sleep(5_500);
      await rcon(`tp ${BOT1} ${AX + 2.5} ${AY} ${AZ + 6.8} 180 0`);
      await rcon(`tp ${BOT2} ${AX + 3.5} ${AY} ${AZ + 6.8} 180 0`);
      await ctx.sleep(400);

      const b1Before = await balance(bot1);
      const b2Before = await balance(bot2);
      const stats1Before = readLifeStats(BOT1);
      const stats2Before = readLifeStats(BOT2);

      await loungeCmd(bot1, "/lounge lifegame join", (t) => /着席|参加|席/.test(t));
      await loungeCmd(bot1, "/lounge lifegame course short", (t) => /ショート|コース/.test(t));
      await loungeCmd(bot1, "/lounge lifegame rate light", (t) => /ライト|レート/.test(t));
      await loungeCmd(bot2, "/lounge lifegame join", (t) => /着席|参加|席/.test(t));
      await loungeCmd(bot1, "/lounge lifegame ready", (t) => /準備完了/.test(t));
      await loungeCmd(bot2, "/lounge lifegame ready", (t) => /準備完了/.test(t));
      await loungeCmd(bot1, "/lounge lifegame start", (t) => /仮押さえ|スタート|開始/.test(t));

      await waitUntil("match 2 entered TURN_READY", async () => {
        const lines = await collectChatBurst(bot1, "/lounge lifegame status", 500);
        const snap = parseStatusSnapshot(lines);
        return snap.phase === "TURN_READY";
      }, 25_000, 300);

      // Progress 1 turn before forfeit
      await loungeCmd(bot1, "/lounge lifegame spin", (t) => /ルーレット|回転/.test(t));
      await ctx.sleep(2_800);
      const midStatus = parseStatusSnapshot(await collectChatBurst(bot1, "/lounge lifegame status", 500));
      if (midStatus.phase === "BRANCH_CHOICE") {
        await loungeCmd(bot1, "/lounge lifegame branch 0", null);
      } else if (
        midStatus.phase === "CAREER_CHOICE" ||
        midStatus.phase === "OPTION_CHOICE" ||
        midStatus.phase === "PARTY_MINIGAME"
      ) {
        await loungeCmd(bot1, "/lounge lifegame option 0", null);
      }
      await ctx.sleep(500);

      // Explicit forfeit by bot2 -> immediate early settlement with 1 remaining human
      const forfeitMsg = await loungeCmd(
        bot2,
        "/lounge lifegame forfeit",
        (t) => /途中棄権|棄権|決着|SETTLEMENT/.test(t)
      );
      ctx.note(`bot2 forfeit: ${forfeitMsg}`);

      let d1Minor = 0;
      let d2Minor = 0;
      await waitUntil("forfeit early settlement conserved & stats updated", async () => {
        const a1 = await balance(bot1);
        const a2 = await balance(bot2);
        d1Minor = Math.round((a1 - b1Before) * 100);
        d2Minor = Math.round((a2 - b2Before) * 100);
        const s1 = readLifeStats(BOT1);
        const s2 = readLifeStats(BOT2);
        return (
          s1.games >= stats1Before.games + 1 &&
          s2.games >= stats2Before.games + 1 &&
          pendingOpsCount() === 0 &&
          d1Minor + d2Minor === 0 &&
          Math.abs(d1Minor) <= LIGHT_CAP_MINOR
        );
      }, 60_000, 1_000);
      ctx.note(`match 2 forfeit settled: d1=${d1Minor} minor, d2=${d2Minor} minor`);

      return `early forfeit settlement conserved: d1=${d1Minor}, d2=${d2Minor} minor, pending_ops=0`;
    }, 180_000);

    await ctx.step("5. 遠隔拒否 (8m超) 確認", async () => {
      await rcon(`tp ${BOT1} ${AX + 20.5} ${AY} ${AZ + 14.0} 180 0`);
      await ctx.sleep(400);
      const farDeny = await loungeCmd(
        bot1,
        "/lounge lifegame join",
        (t) => /8m|近く|離れすぎ|見つかりません|ありません/.test(t)
      );
      ctx.note(`far lifegame join denied: ${farDeny}`);
      return `far (>15m) join rejected: ${farDeny}`;
    }, 60_000);

    await ctx.step("6. クリーン後始末 (卓撤去・DB0・pending0・周辺エンティティ0)", async () => {
      await rcon(`tp ${BOT1} ${AX + 2.5} ${AY} ${AZ + 6.8} 180 0`);
      await ctx.sleep(400);
      const rem1 = await loungeCmd(
        bot1,
        "/lounge remove near",
        (t) => /フグ人生ゲーム/.test(t) && /を撤去しました/.test(t)
      );
      ctx.note(`removed table 1: ${rem1}`);
      await waitUntil(
        "all 3 lifegame items accounted for",
        () => countItem(bot1, "polished_blackstone_slab") === 3,
        8_000
      );

      const leftDb = lQuery(
        "SELECT id FROM lounge_installations WHERE x >= ? AND x <= ? AND z >= ? AND z <= ?",
        [AX - 4, AX + 26, AZ - 4, AZ + 20]
      );
      if (leftDb.length !== 0) {
        throw new Error(`expected 0 installations after cleanup, got ${JSON.stringify(leftDb)}`);
      }
      const pending = pendingOpsCount();
      if (pending !== 0) {
        throw new Error(`expected lounge_pending_ops==0, got ${pending}`);
      }

      const loungeRemItem = await countArenaLoungeEntities("item_display");
      const loungeRemText = await countArenaLoungeEntities("text_display");
      const loungeRemInter = await countArenaLoungeEntities("interaction");
      const remItem = await countArenaEntities("item_display");
      const remText = await countArenaEntities("text_display");
      const remInter = await countArenaEntities("interaction");
      ctx.note(
        `cleanup entity counts: lounge item=${loungeRemItem} text=${loungeRemText} inter=${loungeRemInter}, arena item=${remItem} text=${remText} inter=${remInter}`
      );
      if (loungeRemItem !== 0 || loungeRemText !== 0 || loungeRemInter !== 0) {
        throw new Error(
          `orphan lounge entities remained: item=${loungeRemItem} text=${loungeRemText} inter=${loungeRemInter}`
        );
      }
      if (remItem !== 0 || remInter !== 0) {
        throw new Error(`orphan arena entities remained: item=${remItem} inter=${remInter}`);
      }
      // Untagged text_display may be an unrelated non-lounge visual (e.g. FuguMobBridge
      // HealthNametagService HP display); only treat it as an orphan if sampled NBT
      // contains the lounge marker or lifegame title.
      const untaggedRemText = remText - loungeRemText;
      if (untaggedRemText > 0) {
        const sample = await rcon(
          `data get entity @e[type=minecraft:text_display,x=${AX - 2},y=${AY - 2},z=${AZ - 2},dx=28,dy=12,dz=22,limit=1]`
        );
        ctx.note(`untagged text_display sample (count=${untaggedRemText}): ${sample}`);
        if (sample.includes("fugu_lounge") || sample.includes("フグ人生ゲーム")) {
          throw new Error(
            `orphan lounge text_display remained: untagged=${untaggedRemText}, sample=${sample.slice(0, 400)}`
          );
        }
      }

      return "table removed, DB=0, pending_ops=0, fugu_lounge entities=0";
    }, 120_000);
  } finally {
    try {
      if (bot1) await loungeCmd(bot1, "/lounge lifegame leave", null).catch(() => {});
      if (bot2) await loungeCmd(bot2, "/lounge lifegame leave", null).catch(() => {});
      if (bot1) await loungeCmd(bot1, "/lounge leave", null).catch(() => {});
      if (bot2) await loungeCmd(bot2, "/lounge leave", null).catch(() => {});
      const leftovers = lQuery(
        "SELECT id FROM lounge_installations WHERE x >= ? AND x <= ? AND z >= ? AND z <= ?",
        [AX - 4, AX + 26, AZ - 4, AZ + 20]
      );
      for (const row of leftovers) {
        await rcon(`lounge admin remove ${row.id}`).catch(() => {});
      }
      await rcon(`fill ${AX - 4} ${AY - 2} ${AZ - 4} ${AX + 26} ${AY + 8} ${AZ + 20} minecraft:air`).catch(() => {});
      await rcon(`forceload remove ${AX - 4} ${AZ - 4} ${AX + 26} ${AZ + 20}`).catch(() => {});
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
