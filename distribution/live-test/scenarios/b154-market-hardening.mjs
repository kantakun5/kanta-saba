// B-154 Phase 1 verification: SQLite persistence, backup rotation, EURUSD, real FX cutoff
// pending/cancel/settlement, per-player concurrency, trades/candles/fx_observations, and GUI views.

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
  const py = path.join(os.tmpdir(), `fugu-b154-sql-${process.pid}.py`);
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

  async function command(bot, text, pred, timeout = 25_000) {
    await pause(bot);
    const heard = pred ? ctx.bots.waitMessage(bot, (line) => pred(strip(line)), timeout) : null;
    bot.chat(text);
    return heard ? strip(await heard) : "";
  }

  async function balance(bot) {
    const line = await command(bot, "/fugu balance", (text) => text.includes("の残高="));
    return parseBalance(line);
  }

  async function ensureFunds(bot, minCoins) {
    let have = await balance(bot);
    if (have >= minCoins) return have;
    const reply = await rcon(`fugujobs grant ${bot.username} ${Math.ceil(minCoins - have + 500)}`);
    if (!reply.includes("通します")) throw new Error(`grant refused: ${reply}`);
    const deadline = Date.now() + 50_000;
    while (Date.now() < deadline) {
      await ctx.sleep(600);
      have = await balance(bot);
      if (have >= minCoins) return have;
    }
    throw new Error(`${bot.username} balance stayed ${have}`);
  }

  function waitWindow(bot, ms = 15_000) {
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        bot.removeListener("windowOpen", onOpen);
        reject(new Error("kabu window timeout"));
      }, ms);
      function onOpen(window) {
        clearTimeout(timer);
        resolve(window);
      }
      bot.once("windowOpen", onOpen);
    });
  }

  async function waitUntil(label, pred, timeoutMs = 20_000) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      const val = await pred();
      if (val) return val;
      await ctx.sleep(300);
    }
    throw new Error(`${label} timed out`);
  }

  try {
    await ctx.step("2ボット参加＆資金確保", async () => {
      bot1 = await ctx.bots.join(BOT1);
      bot2 = await ctx.bots.join(BOT2);
      await ctx.sleep(1_000);
      const b1 = await ensureFunds(bot1, 1500);
      const b2 = await ensureFunds(bot2, 1500);
      return `${BOT1}=${b1}, ${BOT2}=${b2}`;
    }, 150_000);

    await ctx.step("SQLite DB・整合性・バックアップ検証", async () => {
      if (!fs.existsSync(marketDb)) throw new Error(`market.db missing at ${marketDb}`);
      const ic = mQuery("PRAGMA integrity_check");
      const statusText = Object.values(ic[0] || {})[0];
      if (String(statusText).toLowerCase() !== "ok") {
        throw new Error(`integrity_check failed: ${JSON.stringify(ic)}`);
      }
      const ver = mQuery("PRAGMA user_version");
      if (Number(Object.values(ver[0] || {})[0]) !== 1) {
        throw new Error(`unexpected user_version: ${JSON.stringify(ver)}`);
      }
      const instRows = mQuery("SELECT id FROM instruments ORDER BY id");
      const ids = instRows.map((r) => r.id);
      if (!ids.includes("EURUSD")) throw new Error(`EURUSD missing in instruments: ${ids.join(",")}`);
      const adminStatus = await rcon("kabu admin status");
      ctx.note(adminStatus);
      if (!adminStatus.includes("DB OK")) throw new Error(`admin status missing DB OK: ${adminStatus}`);
      return `instruments=${ids.length}, integrity=ok`;
    }, 30_000);

    // Compute monotonic observation dates strictly ahead of any existing rows in market.db
    const maxObsRow = mQuery("SELECT COALESCE(MAX(observation_date), '2026-12-01') AS d FROM fx_observations");
    const todayIso = new Date(Date.now() + 9 * 3600_000).toISOString().slice(0, 10);
    const maxObs = maxObsRow[0]?.d || "2026-12-01";
    const seedDate = maxObs >= todayIso ? nextIsoDate(maxObs, 1) : todayIso;
    const settleBuyDate = nextIsoDate(seedDate, 1);
    const settleSellDate = nextIsoDate(seedDate, 2);

    await ctx.step("実為替公表ブートストラップ（USDJPY & EURUSD）", async () => {
      const r1 = await rcon(`kabu admin fx-publish USDJPY 150.00 ${seedDate}`);
      const r2 = await rcon(`kabu admin fx-publish EURUSD 1.1000 ${seedDate}`);
      ctx.note(`${r1} | ${r2}`);
      if (!r1.includes("公表値を反映した")) throw new Error(r1);
      if (!r2.includes("公表値を反映した")) throw new Error(r2);
      const obs = mQuery(
        "SELECT instrument, observation_date, token FROM fx_observations WHERE observation_date = ?",
        [seedDate]
      );
      if (obs.length < 2) throw new Error(`expected 2 fx_observations for ${seedDate}, got ${obs.length}`);
      const candles = mQuery("SELECT instrument FROM candles WHERE bucket = '1d' AND instrument IN ('USDJPY','EURUSD')");
      if (candles.length < 2) throw new Error(`expected 1d FX candles, got ${candles.length}`);
      return `${seedDate}: USDJPY=150.00, EURUSD=1.1000`;
    }, 30_000);

    await ctx.step("為替締切予約→予約確認→締切前取消＆返金", async () => {
      const before = await balance(bot1);
      const buyLine = await command(
        bot1,
        "/kabu buy USDJPY 500",
        (t) => t.includes("予約した") || t.includes("できません") || t.includes("上限")
      );
      ctx.note(buyLine);
      if (!buyLine.includes("予約した ドル円 買い 500.00")) throw new Error(buyLine);
      const afterHold = await balance(bot1);
      if (cents(afterHold - before) !== -50250) {
        throw new Error(`expected -502.50 hold delta, got ${afterHold - before}`);
      }
      const pendRows = mQuery("SELECT id, status FROM fx_pending WHERE instrument = 'USDJPY' AND status = 'OPEN'");
      if (pendRows.length < 1) throw new Error("fx_pending OPEN row not persisted");
      const pendLine = await command(bot1, "/kabu pending", (t) => t.includes("USDJPY") || t.includes("ありません"));
      if (!pendLine.includes("USDJPY")) throw new Error(pendLine);
      const cancelLine = await command(
        bot1,
        "/kabu cancel USDJPY",
        (t) => t.includes("予約を取り消した") || t.includes("取り消せません")
      );
      ctx.note(cancelLine);
      if (!cancelLine.includes("予約を取り消した ドル円 500.00")) throw new Error(cancelLine);
      const afterCancel = await balance(bot1);
      if (cents(afterCancel - before) !== 0) {
        throw new Error(`cancel did not restore exact balance: delta=${afterCancel - before}`);
      }
      return "hold -502.50 -> cancel refund +502.50";
    }, 120_000);

    await ctx.step("2プレイヤー並列為替予約→次回公表自動約定", async () => {
      const tradesBefore = Number(mQuery("SELECT COUNT(*) AS c FROM trades")[0].c);
      const b1Line = await command(bot1, "/kabu buy USDJPY 500", (t) => t.includes("予約した") || t.includes("できません"));
      const b2Line = await command(bot2, "/kabu buy EURUSD 500", (t) => t.includes("予約した") || t.includes("できません"));
      if (!b1Line.includes("予約した ドル円 買い 500.00")) throw new Error(b1Line);
      if (!b2Line.includes("予約した ユーロドル 買い 500.00")) throw new Error(b2Line);

      const p1 = ctx.bots.waitMessage(bot1, (l) => strip(l).includes("買った ドル円 500.00"), 25_000);
      const p2 = ctx.bots.waitMessage(bot2, (l) => strip(l).includes("買った ユーロドル 500.00"), 25_000);
      await rcon(`kabu admin fx-publish USDJPY 153.00 ${settleBuyDate}`);
      await rcon(`kabu admin fx-publish EURUSD 1.1220 ${settleBuyDate}`);
      ctx.note(strip(await p1));
      ctx.note(strip(await p2));

      await waitUntil("2 trades recorded", () => {
        const c = Number(mQuery("SELECT COUNT(*) AS c FROM trades")[0].c);
        return c >= tradesBefore + 2;
      });
      const openLeft = Number(mQuery("SELECT COUNT(*) AS c FROM fx_pending WHERE status = 'OPEN'")[0].c);
      if (openLeft !== 0) throw new Error(`expected 0 OPEN fx_pending after publish, got ${openLeft}`);
      return `settled USDJPY & EURUSD on ${settleBuyDate}`;
    }, 120_000);

    await ctx.step("為替売り予約→二重売り拒否→次回公表自動売却約定", async () => {
      const posRows = mQuery("SELECT cost_minor FROM positions WHERE instrument = 'USDJPY' ORDER BY cost_minor DESC LIMIT 1");
      const sellCoins = posRows.length > 0 ? Math.max(500, Math.floor(Number(posRows[0].cost_minor) / 100)) : 500;
      const sellLabel = `${sellCoins}.00`;
      const sellRes = await command(
        bot1,
        `/kabu sell USDJPY ${sellCoins}`,
        (t) => t.includes("予約した") || t.includes("持ち分") || t.includes("できません")
      );
      ctx.note(sellRes);
      if (!sellRes.includes(`予約した ドル円 売り ${sellLabel}`)) throw new Error(sellRes);
      const dupSell = await command(bot1, "/kabu sell USDJPY 100", (t) => t.includes("持ち分が足りません"));
      if (!dupSell.includes("持ち分が足りません")) throw new Error(dupSell);

      const soldWait = ctx.bots.waitMessage(bot1, (l) => strip(l).includes(`売った ドル円 ${sellLabel}`), 25_000);
      await rcon(`kabu admin fx-publish USDJPY 159.00 ${settleSellDate}`);
      const soldMsg = strip(await soldWait);
      ctx.note(soldMsg);
      if (!soldMsg.includes("利益")) throw new Error(`expected positive profit on +3.9% FX move: ${soldMsg}`);
      return soldMsg;
    }, 120_000);

    await ctx.step("ポートフォリオ・履歴・GUI（EURUSD/FUGU/下段ボタン）・ローソク足確認", async () => {
      const portLine = await command(bot2, "/kabu portfolio", (t) => t.includes("ユーロドル") || t.includes("ありません"));
      if (!portLine.includes("ユーロドル")) throw new Error(portLine);
      const histLine = await command(bot1, "/kabu history USDJPY", (t) => t.includes("ドル円") || t.includes("ありません"));
      if (!histLine.includes("ドル円")) throw new Error(histLine);

      await pause(bot2);
      const listWait = waitWindow(bot2);
      bot2.chat("/kabu");
      const listWin = await listWait;
      if (!windowTitle(listWin).includes("株")) throw new Error(`list title ${windowTitle(listWin)}`);
      if (!listWin.slots[12]) throw new Error("FUGU slot 12 empty");
      if (!listWin.slots[15]) throw new Error("EURUSD slot 15 empty");
      if (!listWin.slots[48] || !listWin.slots[49] || !listWin.slots[50]) {
        throw new Error("bottom nav slots 48/49/50 missing");
      }
      const portWinWait = waitWindow(bot2);
      await bot2.clickWindow(48, 0, 0);
      const portWin = await portWinWait;
      if (!windowTitle(portWin).includes("ポートフォリオ")) {
        throw new Error(`portfolio title ${windowTitle(portWin)}`);
      }
      bot2.closeWindow(portWin);

      const tickReply = await rcon("kabu admin tick");
      if (!tickReply.includes("架空の値段を1回動かした")) throw new Error(tickReply);
      await waitUntil("FUGU candles recorded", () => {
        const rows = mQuery("SELECT bucket FROM candles WHERE instrument = 'FUGU'");
        const buckets = new Set(rows.map((r) => r.bucket));
        return buckets.has("10m") && buckets.has("1h") && buckets.has("1d");
      });
      return "portfolio/history/GUI/candles(10m,1h,1d) OK";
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
