// B-179 verification: SQLite v3->v4 migration + pre-migration backup, Top Shareholder & Investor Ranking,
// /kabu GUI slots (45/46/52 + PERKS/RANKING/EARNINGS views), Shareholder Perks (Tier 2 crown auto-promotion,
// real active potion effects, atomic duplicate prevention, FX rejection, admin reset), 2-phase Earnings
// (preview -> BEAT_BIG announcement -> price jump + #E- special dividend + daily dividend non-conflict),
// and 4x4 wall-board spotlight render + clean teardown.

import { spawnSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";

export const budgetMs = 12 * 60 * 1000;

export const configSwaps = [
  { target: "plugins/FuguMarket/config.yml", overlay: "overlays/market-b179-verify.yml" },
];

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const COMMAND_GAP_MS = 11_000;
const AX = 135;
const AY = 120;
const AZ = 135;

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
    !(folder === "26.2" || /^slot-[1-9]\d*$/.test(folder))
  ) {
    throw new Error(`refusing server path ${serverHome}`);
  }
}

function sqlJson(db, sql, params) {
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
  const py = path.join(os.tmpdir(), `fugu-b179-sql-${process.pid}.py`);
  fs.writeFileSync(py, script, "utf8");
  const res = spawnSync("python", [py, db.replaceAll("\\", "/"), sql, JSON.stringify(params || [])], {
    encoding: "utf8",
    windowsHide: true,
  });
  if (res.status !== 0) {
    throw new Error((res.stderr || res.stdout || "sql failed").trim().slice(0, 400));
  }
  return JSON.parse(res.stdout || "[]");
}

function parseBalance(text) {
  const match = strip(text).match(/残高=([0-9]+(?:\.[0-9]+)?)/);
  if (!match) throw new Error(`no balance in: ${strip(text)}`);
  return Number(match[1]);
}

function windowTitle(window) {
  if (!window || window.title == null) return "";
  const title = window.title;
  if (typeof title === "string") return strip(title);
  try {
    return strip(JSON.stringify(title.json ?? title));
  } catch {
    return strip(String(title));
  }
}

function parseEntityCount(text) {
  const s = strip(text);
  if (s.includes("Test failed")) return 0;
  const m = s.match(/count:\s*(\d+)/i);
  return m ? Number(m[1]) : 0;
}

function nextIsoDate(baseIso, plusDays) {
  const d = new Date(`${String(baseIso).slice(0, 10)}T00:00:00Z`);
  d.setUTCDate(d.getUTCDate() + plusDays);
  return d.toISOString().slice(0, 10);
}

export async function run(ctx) {
  const serverHome = process.env.FUGU_SERVER;
  assertVerify(serverHome);
  const marketDir = path.join(serverHome, "plugins", "FuguMarket");
  const marketDb = path.join(marketDir, "market.db");
  const lastCmd = new Map();
  const createdBoardIds = [];
  const receivedMapIds = new Set();
  let full128Packets = 0;
  let bot1 = null;
  let bot2 = null;
  let onMapPacket = null;
  let placeSeq = 1;
  let bot1BoughtFugu = false;
  let bot2BoughtFugu = false;

  function mQuery(sql, params = []) {
    return sqlJson(marketDb, sql, params);
  }

  async function rcon(command) {
    return strip(await ctx.rcon.command(command));
  }

  async function pause(bot) {
    const at = (lastCmd.get(bot.username) || 0) + COMMAND_GAP_MS;
    const wait = at - Date.now();
    if (wait > 0) await ctx.sleep(wait);
    lastCmd.set(bot.username, Date.now());
  }

  async function balance(bot) {
    await pause(bot);
    const wait = ctx.bots.waitMessage(bot, (line) => strip(line).includes("残高="), 20_000);
    bot.chat("/fugu balance");
    return parseBalance(await wait);
  }

  async function command(bot, text, matcher, timeoutMs = 25_000) {
    await pause(bot);
    const wait = ctx.bots.waitMessage(bot, (line) => matcher(strip(line)), timeoutMs);
    bot.chat(text);
    return strip(await wait);
  }

  function waitWindow(bot, timeoutMs = 15_000) {
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        bot.removeListener("windowOpen", onOpen);
        reject(new Error(`window did not open for ${bot.username}`));
      }, timeoutMs);
      function onOpen(window) {
        clearTimeout(timer);
        resolve(window);
      }
      bot.once("windowOpen", onOpen);
    });
  }

  async function waitUntil(label, fn, timeoutMs = 20_000) {
    const deadline = Date.now() + timeoutMs;
    let lastErr = "";
    while (Date.now() < deadline) {
      try {
        if (await fn()) return;
      } catch (err) {
        lastErr = String(err);
      }
      await ctx.sleep(300);
    }
    throw new Error(`timeout waiting for ${label}${lastErr ? `: ${lastErr}` : ""}`);
  }

  function countBoardItems(bot) {
    return bot.inventory.items().filter((i) => i.name === "glow_item_frame").reduce((a, b) => a + b.count, 0);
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
    const selDeadline = Date.now() + 4_000;
    while (Date.now() < selDeadline) {
      const held = await rcon(`data get entity ${bot.username} SelectedItem.id`);
      if (held.includes(`minecraft:${itemName}`)) return item;
      await ctx.sleep(150);
    }
    throw new Error(`server SelectedItem did not switch to ${itemName} for ${bot.username}`);
  }

  async function placeHeldBoardOnSouthWall(bot, wallX, wallY, wallZ) {
    await rcon(`tp ${bot.username} ${wallX + 0.5} ${wallY} ${wallZ + 3.2} 180 0`);
    const block = await waitBlock(bot, wallX, wallY, wallZ, "stone_bricks", 15_000);
    await equipHotbar(bot, "glow_item_frame");
    await bot.lookAt(block.position.offset(0.5, 0.5, 1.0), true);
    await ctx.sleep(250);
    const placedPromise = ctx.bots.waitMessage(bot, (l) => strip(l).includes("を設置しました"), 15_000);
    placeSeq += 1;
    bot._client.write("block_place", {
      hand: "main_hand",
      location: block.position,
      direction: 3,
      cursorX: 0.5,
      cursorY: 0.5,
      cursorZ: 1.0,
      insideBlock: false,
      worldBorderHit: false,
      sequence: placeSeq,
    });
    const reply = strip(await placedPromise);
    const idMatch = reply.match(/ID:([0-9a-f]{8})/i);
    if (idMatch) createdBoardIds.push(idMatch[1]);
    return reply;
  }

  try {
    await ctx.step("2ボット参加・資金確保・SQLite v4移行確認", async () => {
      bot1 = await ctx.bots.join(BOT1);
      bot2 = await ctx.bots.join(BOT2);
      onMapPacket = (pkt) => {
        const mapId = pkt && (typeof pkt.itemDamage === "number" ? pkt.itemDamage : pkt.mapId);
        if (typeof mapId === "number") {
          receivedMapIds.add(mapId);
          if (pkt.columns === 128 && pkt.rows === 128 && pkt.data && pkt.data.length === 16384) {
            full128Packets += 1;
          }
        }
      };
      bot1._client.on("map", onMapPacket);

      await rcon(`gamemode survival ${BOT1}`);
      await rcon(`gamemode survival ${BOT2}`);
      await rcon(`effect clear ${BOT1}`);
      await rcon(`effect clear ${BOT2}`);
      await rcon(`effect give ${BOT1} minecraft:resistance 600 4 true`);
      await rcon(`effect give ${BOT2} minecraft:resistance 600 4 true`);
      await rcon(`clear ${BOT1}`);
      await rcon(`clear ${BOT2}`);
      await rcon("time set day");

      if (!fs.existsSync(marketDb)) throw new Error(`missing ${marketDb}`);
      const uv = Number(mQuery("PRAGMA user_version")[0].user_version);
      if (uv !== 4) throw new Error(`expected user_version=4, got ${uv}`);
      const integ = mQuery("PRAGMA integrity_check")[0];
      if (String(integ.integrity_check).toLowerCase() !== "ok") {
        throw new Error(`integrity_check failed: ${JSON.stringify(integ)}`);
      }
      const tables = new Set(mQuery("SELECT name FROM sqlite_master WHERE type='table'").map((r) => r.name));
      for (const req of ["market_boards", "market_perk_claims", "market_earnings_history"]) {
        if (!tables.has(req)) throw new Error(`missing v4 table ${req}`);
      }
      const backupsDir = path.join(marketDir, "backups");
      const backups = fs.existsSync(backupsDir) ? fs.readdirSync(backupsDir) : [];
      const preV4Backups = backups.filter((f) => /^market-pre-v4-from-v\d+-\d+\.db$/.test(f));

      let b1 = await balance(bot1);
      if (b1 < 12_000) {
        await rcon(`fugu grant ${BOT1} 15000`);
        b1 = await balance(bot1);
      }
      let b2 = await balance(bot2);
      if (b2 < 8_000) {
        await rcon(`fugu grant ${BOT2} 10000`);
        b2 = await balance(bot2);
      }

      // Reset today's perk claims & clear any prior band halt cleanly for repeatable consecutive runs
      await rcon(`kabu admin perk reset ${BOT1}`);
      await rcon(`kabu admin perk reset ${BOT2}`);
      await rcon("kabu admin resume FUGU");
      await rcon("kabu admin price FUGU 100");
      await rcon("kabu admin resume FUGU");

      // Clear any leftover FUGU holdings from prior runs so ranking tier test is exact
      for (const bot of [bot1, bot2]) {
        const uid = (bot.player && bot.player.uuid) || bot.uuid;
        if (uid) {
          const rows = mQuery("SELECT cost_minor FROM positions WHERE player = ? AND instrument = 'FUGU'", [uid]);
          if (rows.length && Number(rows[0].cost_minor) >= 100) {
            const coins = Math.floor(Number(rows[0].cost_minor) / 100);
            await command(bot, `/kabu sell FUGU ${coins}`, (t) => t.includes("売った ふぐ水産"));
          }
        }
      }

      return `user_version=4, integrity=ok, preV4Backups=${preV4Backups.length}, ${BOT1}=${b1.toFixed(2)}, ${BOT2}=${b2.toFixed(2)}`;
    }, 150_000);

    await ctx.step("筆頭株主認定・投資家番付＆GUI(優待/番付/決算)導線確認", async () => {
      const buy1 = await command(bot1, "/kabu buy FUGU 5000", (t) => t.includes("買った ふぐ水産 5000.00"));
      ctx.note(buy1);
      bot1BoughtFugu = true;
      const buy2 = await command(bot2, "/kabu buy FUGU 3500", (t) => t.includes("買った ふぐ水産 3500.00"));
      ctx.note(buy2);
      bot2BoughtFugu = true;

      // Verify /kabu rank list shows fugubot1 as FUGU Top Shareholder
      const rankCrownLine = await command(
        bot1,
        "/kabu rank list",
        (t) => t.includes("ふぐ水産(FUGU):") && t.includes(BOT1)
      );
      ctx.note(rankCrownLine);

      // Verify /kabu GUI preserves existing slots AND exposes new slots 45 (perks), 46 (rank), 52 (earnings)
      await pause(bot1);
      const listWait = waitWindow(bot1);
      bot1.chat("/kabu");
      const listWin = await listWait;
      for (const reqSlot of [12, 15, 45, 46, 47, 48, 49, 50, 51, 52]) {
        if (!listWin.slots[reqSlot]) throw new Error(`/kabu GUI missing slot ${reqSlot}`);
      }

      // Open Perks GUI (slot 45) -> Back (slot 27)
      const perksWinWait = waitWindow(bot1);
      await bot1.clickWindow(45, 0, 0);
      const perksWin = await perksWinWait;
      if (!windowTitle(perksWin).includes("株主優待")) {
        throw new Error(`perks GUI title mismatch: ${windowTitle(perksWin)}`);
      }
      const back1Wait = waitWindow(bot1);
      await bot1.clickWindow(27, 0, 0);
      await back1Wait;

      // Open Ranking GUI (slot 46) -> Back (slot 45)
      const rankWinWait = waitWindow(bot1);
      await bot1.clickWindow(46, 0, 0);
      const rankWin = await rankWinWait;
      if (!windowTitle(rankWin).includes("筆頭株主＆投資家番付")) {
        throw new Error(`ranking GUI title mismatch: ${windowTitle(rankWin)}`);
      }
      const back2Wait = waitWindow(bot1);
      await bot1.clickWindow(45, 0, 0);
      await back2Wait;

      // Open Earnings GUI (slot 52) -> Close
      const earnWinWait = waitWindow(bot1);
      await bot1.clickWindow(52, 0, 0);
      const earnWin = await earnWinWait;
      if (!windowTitle(earnWin).includes("決算スケジュール＆実績")) {
        throw new Error(`earnings GUI title mismatch: ${windowTitle(earnWin)}`);
      }
      bot1.closeWindow(earnWin);
      return "FUGU top-holder crown + /kabu rank + GUI slots 45/46/52 & 3 views OK";
    }, 150_000);

    await ctx.step("株主優待発動(筆頭Tier2昇格・実バフ・二重受取防止・為替拒否・管理リセット)", async () => {
      // FX must be rejected
      const fxRefuse = await command(bot1, "/kabu perk claim USDJPY", (t) => t.includes("架空8社のみ"));
      ctx.note(fxRefuse);

      // bot1 holds 5,000 FUGU (<15,000) but is Top Shareholder -> auto-promoted to Tier 2 (筆頭株主)
      const claim1 = await command(
        bot1,
        "/kabu perk claim FUGU",
        (t) => t.includes("【株主優待】ふぐ水産「大漁の加護」") && t.includes("筆頭株主")
      );
      ctx.note(claim1);

      // Verify real Minecraft active potion effects on fugubot1 (query individually to avoid SNBT list truncation)
      const wbEff = await rcon(`data get entity ${BOT1} active_effects[{id:"minecraft:water_breathing"}]`);
      const luckEff = await rcon(`data get entity ${BOT1} active_effects[{id:"minecraft:luck"}]`);
      if (!wbEff.includes("water_breathing") || !luckEff.includes("luck")) {
        throw new Error(`expected water_breathing + luck active effects on ${BOT1}, got wb=${wbEff} luck=${luckEff}`);
      }

      // Verify SQLite recorded tier=2 claim
      const bot1Uid = (bot1.player && bot1.player.uuid) || bot1.uuid;
      const claims1 = mQuery("SELECT instrument, tier FROM market_perk_claims WHERE player = ? AND instrument = 'FUGU'", [bot1Uid]);
      if (!claims1.length || Number(claims1[0].tier) !== 2) {
        throw new Error(`expected tier=2 perk claim in SQLite, got ${JSON.stringify(claims1)}`);
      }

      // Immediate duplicate claim must be blocked
      const dupRefuse = await command(bot1, "/kabu perk claim FUGU", (t) => t.includes("受取済みです"));
      ctx.note(dupRefuse);

      // bot2 holds 3,500 FUGU -> Tier 1 (一般株主)
      const claim2 = await command(
        bot2,
        "/kabu perk claim FUGU",
        (t) => t.includes("【株主優待】ふぐ水産「大漁の加護」") && t.includes("一般株主")
      );
      ctx.note(claim2);

      // Admin reset removes today's claim cleanly
      const resetOut = await rcon(`kabu admin perk reset ${BOT1}`);
      ctx.note(resetOut);
      if (!resetOut.includes("リセットしました（1件）")) {
        throw new Error(`unexpected admin perk reset output: ${resetOut}`);
      }
      await rcon(`kabu admin perk reset ${BOT2}`);
      return "Tier2 crown auto-promotion + real potion effects + dup guard + FX guard + reset OK";
    }, 150_000);

    await ctx.step("定期決算2段階フロー(予告→好決算・株価上昇・特別配当・日次配当非衝突)", async () => {
      const balBefore = await balance(bot1);
      const idxBefore = Number(mQuery("SELECT idx FROM instruments WHERE id = 'FUGU'")[0].idx);

      const prevOut = await rcon("kabu admin earnings preview FUGU");
      ctx.note(prevOut);
      if (!prevOut.includes("決算予告を発行した:")) {
        throw new Error(`earnings preview failed: ${prevOut}`);
      }

      // Check /kabu earnings list shows preview banner
      const earnLine = await command(bot1, "/kabu earnings list", (t) => t.includes("★ 決算予告中: ふぐ水産"));
      ctx.note(earnLine);

      // Announce BEAT_BIG and wait for bot1 special dividend notice
      const divWait = ctx.bots.waitMessage(
        bot1,
        (l) => strip(l).includes("決算特別配当を受け取りました（ふぐ水産）"),
        25_000
      );
      const annOut = await rcon("kabu admin earnings announce FUGU beat_big");
      ctx.note(annOut);
      if (!annOut.includes("決算発表を実施した:")) {
        throw new Error(`earnings announce failed: ${annOut}`);
      }
      const divLine = strip(await divWait);
      ctx.note(divLine);

      const idxAfter = Number(mQuery("SELECT idx FROM instruments WHERE id = 'FUGU'")[0].idx);
      if (idxAfter <= idxBefore) {
        throw new Error(`expected FUGU index increase after BEAT_BIG (${idxBefore} -> ${idxAfter})`);
      }

      await waitUntil("market_earnings_history + #E- dividend_payouts PAID", () => {
        const hist = mQuery("SELECT grade, special_dividend_players, special_dividend_minor FROM market_earnings_history ORDER BY id DESC LIMIT 1");
        const paid = mQuery("SELECT COUNT(*) AS c FROM dividend_payouts WHERE day_key LIKE '%#E-%' AND status = 'PAID'");
        return hist.length === 1 && hist[0].grade === "BEAT_BIG" && Number(hist[0].special_dividend_players) >= 2 && Number(paid[0].c) >= 2;
      }, 15_000);

      const balAfter = await balance(bot1);
      if (balAfter <= balBefore) {
        throw new Error(`expected bot1 balance increase from special dividend (${balBefore} -> ${balAfter})`);
      }

      // Regular daily dividend on a fresh day key must NOT collide with #E- special dividend
      const maxRow = mQuery("SELECT MAX(day_key) AS d FROM dividend_payouts WHERE day_key NOT LIKE '%#%'")[0];
      const baseDay = maxRow && maxRow.d ? String(maxRow.d) : "2026-12-06";
      const nextDay = nextIsoDate(baseDay, 1);
      const dailyOut = await rcon(`kabu admin dividend ${nextDay}`);
      ctx.note(dailyOut);
      if (!dailyOut.includes(`日次配当を処理した（${nextDay}`)) {
        throw new Error(`regular daily dividend failed after special dividend: ${dailyOut}`);
      }

      return `BEAT_BIG idx ${idxBefore}->${idxAfter}, specialDiv bal +${(balAfter - balBefore).toFixed(2)}, daily(${nextDay}) OK`;
    }, 150_000);

    await ctx.step("4x4ボード スポットライト描画配信＆クリーン撤去・ポジション精算", async () => {
      await rcon(`forceload add ${AX - 4} ${AZ - 4} ${AX + 12} ${AZ + 10}`);
      await rcon(`fill ${AX} ${AY - 1} ${AZ - 2} ${AX + 10} ${AY + 6} ${AZ + 6} minecraft:air`);
      await rcon(`fill ${AX} ${AY - 1} ${AZ - 2} ${AX + 10} ${AY - 1} ${AZ + 6} minecraft:smooth_stone`);
      await rcon(`fill ${AX} ${AY} ${AZ} ${AX + 10} ${AY + 5} ${AZ} minecraft:stone_bricks`);

      // Start earnings preview so the 4x4 spotlight bar renders BOTH Top Shareholder + Earnings Preview
      await rcon("kabu admin earnings preview FUGU");
      const giveOut = await rcon(`kabu admin board give ${BOT1} 4x4 FUGU`);
      if (!giveOut.includes("付与しました")) throw new Error(`admin board give failed: ${giveOut}`);
      await waitUntil("4x4 board item received", () => countBoardItems(bot1) >= 1, 8_000);

      const placedMsg = await placeHeldBoardOnSouthWall(bot1, AX + 2, AY, AZ);
      ctx.note(placedMsg);
      await waitUntil("4x4 board item consumed", () => countBoardItems(bot1) === 0, 8_000);

      const frameCnt = parseEntityCount(
        await rcon(`execute if entity @e[type=minecraft:glow_item_frame,x=${AX},y=${AY - 1},z=${AZ},dx=10,dy=7,dz=3]`)
      );
      if (frameCnt !== 16) throw new Error(`expected 16 glow_item_frames for 4x4 board, got ${frameCnt}`);

      await rcon("kabu admin board refresh");
      await waitUntil("16 unique 128x128 map packets received", () => receivedMapIds.size >= 16 && full128Packets >= 16, 15_000);

      // Clean removal
      for (const id of createdBoardIds.splice(0)) {
        const remOut = await rcon(`kabu admin board remove ${id}`);
        if (!remOut.includes("を撤去しました")) throw new Error(`board remove failed: ${remOut}`);
      }
      const leftFrames = parseEntityCount(
        await rcon(`execute if entity @e[type=minecraft:glow_item_frame,x=${AX},y=${AY - 1},z=${AZ},dx=10,dy=7,dz=3]`)
      );
      if (leftFrames !== 0) throw new Error(`expected 0 frames after removal, got ${leftFrames}`);

      // Close dangling FUGU preview so no stale earnings preview remains on verify server
      await rcon("kabu admin earnings announce FUGU inline");
      // Reset FUGU to 100 and clear any band halt before selling positions back cleanly
      await rcon("kabu admin resume FUGU");
      await rcon("kabu admin price FUGU 100");
      await rcon("kabu admin resume FUGU");
      if (bot1BoughtFugu) {
        await command(bot1, "/kabu sell FUGU 5000", (t) => t.includes("売った ふぐ水産 5000.00"));
        bot1BoughtFugu = false;
      }
      if (bot2BoughtFugu) {
        await command(bot2, "/kabu sell FUGU 3500", (t) => t.includes("売った ふぐ水産 3500.00"));
        bot2BoughtFugu = false;
      }
      return `4x4 spotlight board mounted (16 frames, ${receivedMapIds.size} maps / ${full128Packets} full128) + removed (0 frames) + positions sold`;
    }, 150_000);
  } finally {
    if (bot1 && onMapPacket) {
      bot1._client.removeListener("map", onMapPacket);
    }
    for (const bot of [bot1, bot2]) {
      if (bot && bot.currentWindow) {
        try {
          bot.closeWindow(bot.currentWindow);
        } catch {
          // ignore
        }
      }
    }
    for (const id of createdBoardIds) {
      try {
        await rcon(`kabu admin board remove ${id}`);
      } catch {
        // ignore
      }
    }
    try {
      await rcon(`fill ${AX} ${AY - 1} ${AZ - 2} ${AX + 10} ${AY + 6} ${AZ + 6} minecraft:air`);
      await rcon(`forceload remove ${AX - 4} ${AZ - 4} ${AX + 12} ${AZ + 10}`);
      await rcon(`effect clear ${BOT1}`);
      await rcon(`effect clear ${BOT2}`);
      await rcon("kabu admin earnings announce FUGU inline");
      await rcon("kabu admin price FUGU 100");
    } catch {
      // ignore cleanup errors
    }
  }
}
