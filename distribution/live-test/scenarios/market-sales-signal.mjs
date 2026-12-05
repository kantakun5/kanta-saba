// B-083 follow-up. Parent runs this. Do not run it from the implementation chat.
//
// One netherite scrap sold to /shop is about 2000 coins (80% of the table 2500) and is a
// YAMA mineral. With noise, mob, and jobs signals at 0, and the default 100 coins per bp,
// that sale should lift やま鉱山 by 20 bp (capped at 40, and by the daily band).
// さくら鉄道 has no item theme, so its index stays.
// Player /trade and the auction are not in item_trade_log. This scenario uses the server shop.

import { spawnSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";

export const budgetMs = 8 * 60 * 1000;

export const configSwaps = [
  { target: "plugins/FuguMarket/config.yml", overlay: "overlays/market-sales.yml" },
];

const BOT = "fugubot1";
const COMMAND_GAP_MS = 11_000;

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

function assertVerify(serverHome) {
  if (!serverHome) throw new Error("FUGU_SERVER is not set");
  const folder = path.basename(serverHome.replace(/[\\/]+$/, ""));
  if (serverHome.includes("コピー") || serverHome.includes("26.2 - ") || !(folder === "26.2" || /^slot-[1-9]\d*$/.test(folder))) {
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
  const py = path.join(os.tmpdir(), `fugu-market-sales-sql-${process.pid}.py`);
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

function countItem(bot, name) {
  return bot.inventory
    .items()
    .filter((item) => item && item.name === name)
    .reduce((sum, item) => sum + item.count, 0);
}

function findSlot(window, name, from) {
  const slots = window.slots || [];
  for (let i = from; i < slots.length; i += 1) {
    const slot = slots[i];
    if (slot && slot.name === name && slot.count >= 1) return i;
  }
  return -1;
}

function waitWindow(bot, ms = 12_000) {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      bot.removeListener("windowOpen", onOpen);
      reject(new Error("shop window timeout"));
    }, ms);
    function onOpen(window) {
      clearTimeout(timer);
      resolve(window);
    }
    bot.once("windowOpen", onOpen);
  });
}

function bandHigh(dayOpen) {
  return Math.floor((dayOpen * 10_800) / 10_000);
}

export async function run(ctx) {
  const serverHome = process.env.FUGU_SERVER;
  assertVerify(serverHome);
  const database = path.join(serverHome, "plugins", "FuguCore", "fugu-core.db");
  const marketDbPath = path.join(serverHome, "plugins", "FuguMarket", "market.db");
  const bookPath = path.join(serverHome, "plugins", "FuguMarket", "market.book");
  const lastCmd = new Map();
  let bot = null;

  function query(sql, params) {
    return sqlJson(database, sql, params);
  }

  function readBook() {
    if (fs.existsSync(marketDbPath)) {
      const rows = sqlJson(
        marketDbPath,
        "SELECT id, idx, day_open, updated_at_ms FROM instruments WHERE id IN ('YAMA', 'SAKURA')",
        []
      );
      const byId = new Map(rows.map((r) => [r.id, r]));
      function dbRow(id) {
        const r = byId.get(id);
        if (!r) throw new Error(`market.db missing ${id}`);
        return { index: Number(r.idx), dayOpen: Number(r.day_open), updatedAt: Number(r.updated_at_ms) };
      }
      return { YAMA: dbRow("YAMA"), SAKURA: dbRow("SAKURA") };
    }
    const text = fs.readFileSync(bookPath, "utf8");
    function row(id) {
      const line = text.split(/\r?\n/).find((item) => item.startsWith(`I ${id} `));
      if (!line) throw new Error(`book missing ${id}`);
      const parts = line.trim().split(/\s+/);
      return { index: Number(parts[2]), dayOpen: Number(parts[3]), updatedAt: Number(parts[6]) };
    }
    return { YAMA: row("YAMA"), SAKURA: row("SAKURA") };
  }

  async function rcon(command) {
    return strip(await ctx.rcon.command(command));
  }

  async function pause() {
    const at = (lastCmd.get(BOT) || 0) + COMMAND_GAP_MS;
    const wait = at - Date.now();
    if (wait > 0) await ctx.sleep(wait);
    lastCmd.set(BOT, Date.now());
  }

  async function tickAndWait(before) {
    const reply = await rcon("kabu admin tick");
    ctx.note(reply.slice(0, 180));
    if (!reply.includes("架空の値段を1回動かした")) throw new Error(reply);
    const deadline = Date.now() + 20_000;
    let last = before;
    while (Date.now() < deadline) {
      await ctx.sleep(400);
      last = readBook();
      if (last.YAMA.updatedAt !== before.YAMA.updatedAt) return last;
    }
    throw new Error(`tick did not land; updatedAt stayed ${before.YAMA.updatedAt}`);
  }

  try {
    await ctx.step("参加", async () => {
      bot = await ctx.bots.join(BOT);
      await rcon(`effect give ${BOT} minecraft:resistance 300 4 true`);
      await ctx.sleep(1_000);
      return bot.username;
    }, 40_000);

    const flushed = await ctx.step("前の窓をティックで流す", async () => tickAndWait(readBook()), 40_000);

    const sale = await ctx.step("ネザライトの破片を1個売る", async () => {
      const beforeId = Number(query("SELECT COALESCE(MAX(id), 0) AS id FROM item_trade_log", [])[0].id);
      await rcon(`clear ${BOT}`);
      const cleared = Date.now() + 8_000;
      while (Date.now() < cleared) {
        if (bot.inventory.items().length === 0) break;
        await ctx.sleep(200);
      }
      await rcon(`give ${BOT} minecraft:netherite_scrap 1`);
      const gave = Date.now() + 8_000;
      while (Date.now() < gave) {
        if (countItem(bot, "netherite_scrap") >= 1) break;
        await ctx.sleep(200);
      }
      if (countItem(bot, "netherite_scrap") < 1) throw new Error("scrap was not given");
      await pause();
      const pending = waitWindow(bot);
      bot.chat("/shop sell");
      const window = await pending;
      await ctx.sleep(700);
      const start = Number.isFinite(window.inventoryStart) ? window.inventoryStart : 54;
      const slot = findSlot(window, "netherite_scrap", start);
      if (slot < 0) throw new Error(`scrap not in shop window from ${start}`);
      const heard = ctx.bots.waitMessage(bot, (line) => /売却|値段が決まっていない|買い取れ/.test(strip(line)), 20_000);
      await bot.clickWindow(slot, 0, 1);
      const line = strip(await heard);
      ctx.note(line.slice(0, 240));
      if (!line.includes("売却")) throw new Error(line);
      const match = line.match(/\+([0-9]+)(?:\.([0-9]+))?/);
      if (!match) throw new Error(`no payout in ${line}`);
      const frac = (match[2] || "").padEnd(2, "0").slice(0, 2);
      const minor = Number(match[1]) * 100 + Number(frac);
      if (minor < 10_000) throw new Error(`payout ${minor} minor is under 100 coins`);
      const loggedAt = Date.now() + 15_000;
      let row = null;
      while (Date.now() < loggedAt) {
        const rows = query(
          "SELECT id, channel, direction, amount_minor FROM item_trade_log WHERE id > ? AND target_id = ? ORDER BY id",
          [beforeId, "minecraft:netherite_scrap"]
        );
        if (rows.length) {
          row = rows[rows.length - 1];
          break;
        }
        await ctx.sleep(300);
      }
      if (!row) throw new Error("scrap was not written to item_trade_log");
      if ((row.channel !== "server_shop" && row.channel !== "villager") || row.direction !== "sell") {
        throw new Error(`logged ${row.channel} ${row.direction}`);
      }
      if (Number(row.amount_minor) !== minor) {
        throw new Error(`logged minor ${row.amount_minor} chat ${minor}`);
      }
      try {
        bot.closeWindow(window);
      } catch {
        // already closed
      }
      return { minor, coins: Math.floor(minor / 100) };
    }, 90_000);

    await ctx.step("やま鉱山だけ上がる", async () => {
      const after = await tickAndWait(flushed);
      const room = bandHigh(flushed.YAMA.dayOpen) - flushed.YAMA.index;
      if (room <= 0) throw new Error(`YAMA is already on the daily edge at ${flushed.YAMA.index}`);
      const saleBps = Math.floor(sale.coins / 100);
      const least = Math.min(saleBps, room, 40);
      const delta = after.YAMA.index - flushed.YAMA.index;
      ctx.note(`YAMA ${flushed.YAMA.index} -> ${after.YAMA.index} (${delta} bp), sale ${sale.coins} coins`);
      if (delta < least) throw new Error(`YAMA moved ${delta}, want at least ${least}`);
      if (delta > 40) throw new Error(`YAMA moved ${delta}, cap is 40`);
      if (after.SAKURA.index !== flushed.SAKURA.index) {
        throw new Error(`SAKURA moved ${flushed.SAKURA.index} -> ${after.SAKURA.index}`);
      }
      return `YAMA +${delta}`;
    }, 40_000);
  } finally {
    if (bot && bot.currentWindow) {
      try {
        bot.closeWindow(bot.currentWindow);
      } catch {
        // already closed
      }
    }
  }
}
