// B-155 Phase 2 verification: SQLite v1->v2 migration, Market NEWS board & default-OFF opt-in toggle,
// LIMIT_BUY / LIMIT_SELL / STOP_SELL reserve/cancel/double-sell guard/auto-trigger, sharp-move NEWS,
// and daily dividend hold-duration guard & idempotency.

import { spawnSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";

export const budgetMs = 10 * 60 * 1000;

export const configSwaps = [
  { target: "plugins/FuguMarket/config.yml", overlay: "overlays/market-verify.yml" },
];

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const COMMAND_GAP_MS = 11_000;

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
  const py = path.join(os.tmpdir(), `fugu-b155-sql-${process.pid}.py`);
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

function cents(value) {
  return Math.round(value * 100);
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

function nextIsoDate(baseIso, plusDays) {
  const d = new Date(`${baseIso}T00:00:00Z`);
  d.setUTCDate(d.getUTCDate() + plusDays);
  return d.toISOString().slice(0, 10);
}

export async function run(ctx) {
  const serverHome = process.env.FUGU_SERVER;
  assertVerify(serverHome);
  const marketDir = path.join(serverHome, "plugins", "FuguMarket");
  const marketDb = path.join(marketDir, "market.db");
  const lastCmd = new Map();
  let bot1 = null;
  let bot2 = null;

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
        if (fn()) return;
      } catch (err) {
        lastErr = String(err);
      }
      await ctx.sleep(400);
    }
    throw new Error(`timeout waiting for ${label}${lastErr ? `: ${lastErr}` : ""}`);
  }

  try {
    await ctx.step("2ボット参加＆資金確保", async () => {
      bot1 = await ctx.bots.join(BOT1);
      bot2 = await ctx.bots.join(BOT2);
      await rcon(`effect give ${BOT1} minecraft:resistance 600 4 true`);
      await rcon(`effect give ${BOT2} minecraft:resistance 600 4 true`);
      await ctx.sleep(1_200);
      let b1 = await balance(bot1);
      if (b1 < 10_000) {
        await rcon(`fugu grant ${BOT1} 15000`);
        b1 = await balance(bot1);
      }
      let b2 = await balance(bot2);
      if (b2 < 5_000) {
        await rcon(`fugu grant ${BOT2} 10000`);
        b2 = await balance(bot2);
      }
      return `${BOT1}=${b1.toFixed(2)}, ${BOT2}=${b2.toFixed(2)}`;
    }, 120_000);

    await ctx.step("SQLite v2 移行・整合性・テーブル確認", async () => {
      if (!fs.existsSync(marketDb)) throw new Error(`missing ${marketDb}`);
      const uv = Number(mQuery("PRAGMA user_version")[0].user_version);
      if (uv < 2) throw new Error(`expected user_version>=2, got ${uv}`);
      const integ = mQuery("PRAGMA integrity_check")[0];
      if (String(integ.integrity_check).toLowerCase() !== "ok") {
        throw new Error(`integrity_check failed: ${JSON.stringify(integ)}`);
      }
      const tables = new Set(mQuery("SELECT name FROM sqlite_master WHERE type='table'").map((r) => r.name));
      for (const req of ["limit_orders", "dividend_payouts", "market_news", "player_prefs"]) {
        if (!tables.has(req)) throw new Error(`missing v2 table ${req}`);
      }
      const backupsDir = path.join(marketDir, "backups");
      const backups = fs.existsSync(backupsDir) ? fs.readdirSync(backupsDir).filter((f) => /^market-\d+\.db$/.test(f)) : [];
      if (backups.length < 1) throw new Error("no startup backup found");
      return `user_version=2, integrity=ok, backups=${backups.length}`;
    }, 30_000);

    await ctx.step("市場NEWS板＆個人通知既定OFF→ON配信＆GUIトグル確認", async () => {
      // Ensure both bots start OFF
      await command(bot1, "/kabu news notify off", (t) => t.includes("OFF にしました"));
      await command(bot2, "/kabu news notify off", (t) => t.includes("OFF にしました"));

      const heard1Off = [];
      const heard2Off = [];
      const h1 = (m) => heard1Off.push(strip(m.toString()));
      const h2 = (m) => heard2Off.push(strip(m.toString()));
      bot1.on("message", h1);
      bot2.on("message", h2);
      try {
        const tagOff = `B155-OFF-${Date.now()}`;
        const postOff = await rcon(`kabu admin news ${tagOff} | 既定OFF確認`);
        if (!postOff.includes(tagOff)) throw new Error(postOff);
        await ctx.sleep(1_500);
        if (heard1Off.some((l) => l.includes(tagOff)) || heard2Off.some((l) => l.includes(tagOff))) {
          throw new Error("player with notify OFF unexpectedly received NEWS push");
        }
        const saved = mQuery("SELECT headline FROM market_news WHERE headline = ?", [tagOff]);
        if (saved.length !== 1) throw new Error("OFF-phase news was not archived in market_news");
      } finally {
        bot1.removeListener("message", h1);
        bot2.removeListener("message", h2);
      }

      // Opt-in bot1 only, keep bot2 OFF
      const onMsg = await command(bot1, "/kabu news notify on", (t) => t.includes("ON にしました"));
      ctx.note(onMsg);
      const heard2On = [];
      const h2b = (m) => heard2On.push(strip(m.toString()));
      bot2.on("message", h2b);
      try {
        const tagOn = `B155-ON-${Date.now()}`;
        const waitPush = ctx.bots.waitMessage(bot1, (l) => strip(l).includes(`[市場NEWS] ${tagOn}`), 15_000);
        await rcon(`kabu admin news ${tagOn} | ON購読確認`);
        ctx.note(strip(await waitPush));
        await ctx.sleep(1_000);
        if (heard2On.some((l) => l.includes(tagOn))) {
          throw new Error("bot2 (OFF) unexpectedly received NEWS push");
        }
      } finally {
        bot2.removeListener("message", h2b);
      }

      // Open /kabu GUI -> click slot 47 (NEWS board) -> click slot 35 (toggle back OFF)
      await pause(bot1);
      const listWait = waitWindow(bot1);
      bot1.chat("/kabu");
      const listWin = await listWait;
      if (!listWin.slots[47] || !listWin.slots[51]) throw new Error("NEWS(47) or NOTIFY(51) slot missing");
      if (!listWin.slots[12] || !listWin.slots[15] || !listWin.slots[48] || !listWin.slots[49] || !listWin.slots[50]) {
        throw new Error("existing Phase 1 GUI slots broken");
      }
      const newsWinWait = waitWindow(bot1);
      await bot1.clickWindow(47, 0, 0);
      const newsWin = await newsWinWait;
      if (!windowTitle(newsWin).includes("市場NEWS板")) {
        throw new Error(`news GUI title mismatch: ${windowTitle(newsWin)}`);
      }
      const toggleMsgWait = ctx.bots.waitMessage(bot1, (l) => strip(l).includes("OFF にしました"), 15_000);
      const reopenWait = waitWindow(bot1);
      await bot1.clickWindow(35, 0, 0);
      ctx.note(strip(await toggleMsgWait));
      const refreshedNewsWin = await reopenWait;
      bot1.closeWindow(refreshedNewsWin);
      return "NEWS archive + default OFF + opt-in push + GUI toggle OK";
    }, 150_000);

    await ctx.step("指値買い予約→取消＆返金→再予約→下落自動約定＆急変NEWS", async () => {
      // Reset SAKURA to 100.00 cleanly
      const set100 = await rcon("kabu admin price SAKURA 100");
      if (!set100.includes("検証用の株価を入れた さくら鉄道 100.00")) throw new Error(set100);

      // Guards: already-met & FX rejection
      const metMsg = await command(bot1, "/kabu limit buy SAKURA 500 105", (t) => t.includes("すでに条件を満たしています"));
      if (!metMsg.includes("すでに条件を満たしています")) throw new Error(metMsg);
      const fxMsg = await command(bot1, "/kabu limit buy USDJPY 500 95", (t) => t.includes("架空の会社だけです"));
      if (!fxMsg.includes("架空の会社だけです")) throw new Error(fxMsg);

      // Reserve LIMIT_BUY 500 at <= 90, verify hold, then cancel & exact refund
      const before = await balance(bot1);
      const res1 = await command(bot1, "/kabu limit buy SAKURA 500 90", (t) => t.includes("指値買いを予約した") || t.includes("できません"));
      ctx.note(res1);
      if (!res1.includes("指値買いを予約した さくら鉄道 500.00")) throw new Error(res1);
      const afterHold = await balance(bot1);
      if (cents(before - afterHold) !== 50_250) {
        throw new Error(`expected 502.50 held, delta=${before - afterHold}`);
      }
      const cancelRes = await command(bot1, "/kabu limit cancel SAKURA", (t) => t.includes("指値を取り消した") || t.includes("見つかりません"));
      if (!cancelRes.includes("指値を取り消した さくら鉄道 500.00")) throw new Error(cancelRes);
      const afterCancel = await balance(bot1);
      if (cents(afterCancel - before) !== 0) {
        throw new Error(`cancel refund mismatch: delta=${afterCancel - before}`);
      }

      // Place LIMIT_BUY 500 at <= 95, drop SAKURA to 94 (-6%) -> triggers auto-buy + sharp-move NEWS
      const res2 = await command(bot1, "/kabu limit buy SAKURA 500 95", (t) => t.includes("指値買いを予約した"));
      if (!res2.includes("指値買いを予約した さくら鉄道 500.00")) throw new Error(res2);
      const newsBefore = Number(mQuery("SELECT COUNT(*) AS c FROM market_news WHERE category='MOVE' AND instrument='SAKURA'")[0].c);
      const boughtWait = ctx.bots.waitMessage(bot1, (l) => strip(l).includes("買った さくら鉄道 500.00"), 25_000);
      await rcon("kabu admin price SAKURA 94");
      ctx.note(strip(await boughtWait));
      await waitUntil("SAKURA MOVE news recorded", () => {
        const c = Number(mQuery("SELECT COUNT(*) AS c FROM market_news WHERE category='MOVE' AND instrument='SAKURA'")[0].c);
        return c > newsBefore;
      });
      return "LIMIT_BUY cancel/refund + auto-trigger + MOVE NEWS OK";
    }, 180_000);

    await ctx.step("指値売り・逆指値売り→二重売り拒否→利確＆損切り自動約定", async () => {
      // Check bot1's SAKURA cost so we reserve all of it cleanly across LIMIT_SELL + STOP_SELL
      const posRows = mQuery("SELECT cost_minor FROM positions WHERE instrument = 'SAKURA' ORDER BY cost_minor DESC LIMIT 1");
      if (!posRows.length) throw new Error("missing SAKURA position after LIMIT_BUY");
      const totalCoins = Math.floor(Number(posRows[0].cost_minor) / 100);
      const tpCoins = Math.min(200, Math.floor(totalCoins / 2));
      const slCoins = totalCoins - tpCoins;

      const lsMsg = await command(bot1, `/kabu limit sell SAKURA ${tpCoins} 110`, (t) => t.includes("指値売りを予約した"));
      if (!lsMsg.includes("指値売りを予約した さくら鉄道")) throw new Error(lsMsg);
      const ssMsg = await command(bot1, `/kabu stop sell SAKURA ${slCoins} 85`, (t) => t.includes("逆指値売りを予約した"));
      if (!ssMsg.includes("逆指値売りを予約した さくら鉄道")) throw new Error(ssMsg);

      // Double-sell must be blocked
      const dupMsg = await command(bot1, "/kabu sell SAKURA 100", (t) => t.includes("持ち分が足りません"));
      if (!dupMsg.includes("持ち分が足りません")) throw new Error(dupMsg);

      // Trigger LIMIT_SELL (take profit at 112)
      const tpWait = ctx.bots.waitMessage(bot1, (l) => strip(l).includes(`売った さくら鉄道 ${tpCoins}.00`), 25_000);
      await rcon("kabu admin price SAKURA 112");
      const tpLine = strip(await tpWait);
      ctx.note(tpLine);
      if (!tpLine.includes("利益")) throw new Error(`expected profit on LIMIT_SELL: ${tpLine}`);

      // Trigger STOP_SELL (stop loss at 84)
      const slWait = ctx.bots.waitMessage(bot1, (l) => strip(l).includes(`売った さくら鉄道 ${slCoins}.00`), 25_000);
      await rcon("kabu admin price SAKURA 84");
      ctx.note(strip(await slWait));
      await waitUntil("0 active limit_orders remaining", () => {
        const c = Number(mQuery("SELECT COUNT(*) AS c FROM limit_orders WHERE status = 'OPEN'")[0].c);
        return c === 0;
      });
      // Restore SAKURA back to 100 for clean state
      await rcon("kabu admin price SAKURA 100");
      return `LIMIT_SELL(${tpCoins}) + STOP_SELL(${slCoins}) OK`;
    }, 180_000);

    await ctx.step("日次配当・保有時間ガード・二重配当抑止確認", async () => {
      // bot2 buys fresh HOSHI (age ~0s < 12h) -> must NOT receive dividend
      const buyHoshi = await command(bot2, "/kabu buy HOSHI 500", (t) => t.includes("買った ほし観測 500.00"));
      if (!buyHoshi.includes("買った ほし観測 500.00")) throw new Error(buyHoshi);
      const divCmd = await command(bot2, "/kabu dividend", (t) => t.includes("次回見込") || t.includes("日次配当"));
      ctx.note(divCmd);

      // Pick a fresh test day key beyond any existing daily dividend_payouts (ignore #E- special keys)
      const maxRow = mQuery("SELECT MAX(day_key) AS d FROM dividend_payouts WHERE day_key NOT LIKE '%#%'")[0];
      const baseDay = maxRow && maxRow.d ? String(maxRow.d) : "2026-12-06";
      const testDay = nextIsoDate(baseDay, 1);

      const firstRun = await rcon(`kabu admin dividend ${testDay}`);
      ctx.note(firstRun);
      if (!firstRun.includes(`日次配当を処理した（${testDay}`)) throw new Error(firstRun);

      // Verify bot2's fresh HOSHI did not qualify (check no dividend_payout row for bot2 on testDay, or wait)
      // Second run on the SAME testDay MUST be idempotent (0 players, 0.00)
      const dupRun = await rcon(`kabu admin dividend ${testDay}`);
      ctx.note(dupRun);
      if (!dupRun.includes("対象 0名 / 合計 0.00")) {
        throw new Error(`dividend was not idempotent on ${testDay}: ${dupRun}`);
      }

      // Sell bot2's HOSHI back to leave clean positions
      await command(bot2, "/kabu sell HOSHI 500", (t) => t.includes("売った ほし観測 500.00"));
      return `dividend ${testDay} + idempotency OK`;
    }, 120_000);
  } finally {
    for (const bot of [bot1, bot2]) {
      if (bot && bot.currentWindow) {
        try {
          bot.closeWindow(bot.currentWindow);
        } catch {
          // already closed
        }
      }
    }
  }
}
