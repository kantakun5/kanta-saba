// Jobs bracket tax, sign-shop 2%, and /trade 2% on the verify Paper server.
// Bots are fugubot1..3 and join as 26.1 through Via. Console RCON runs
// `fugujobs grant` (the player must be online). Player commands stay 11s apart.
//
// Core sqlite is opened read-only, same as holdings.mjs. Paper is the single
// writer, so this scenario does not delete today's jobs_daily_income row.
// Coin checks are deltas from the before-state. A zero Tokyo day (rolls at
// 02:00) makes the first `fugujobs grant fugubot1 600` land as player +600.00
// (0% through 2000). Brackets: 2000 at 0%, 6000 at 5%, 12000 at 10%, above at 20%.
// A coin on a boundary stays in the lower rate. A later row uses the same bands.
//
// Sign copy follows TAX-COPY: the buyer line is `購入:` at the displayed price,
// and `（税 2%: 2.00）` is on the owner's `売上:` line. The sign's 4th line
// stays the owner name. /trade is the real GUI (+100, confirm, 3s, final).

import crypto from "node:crypto";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { spawnSync } from "node:child_process";

export const budgetMs = 10 * 60 * 1000;

const COMMAND_GAP_MS = 11_000;
const UNIT = 100;
const BAND_2000 = 2000 * UNIT;
const BAND_6000 = 6000 * UNIT;
const BAND_12000 = 12000 * UNIT;
const GRANT_600 = 600 * UNIT;
const SHOP_PRICE = 100 * UNIT;
const TRADE_OFFER = 100 * UNIT;
const TOP_SLICE = 100 * UNIT;
const TREASURY_ID = "00000000-0000-0000-0000-000000000001";
const TREASURY = `player:${TREASURY_ID}:fugu_coin`;
const SOURCE = "system:source";
const SINK = "system:sink";
const PLUS_100_SLOT = 39;
const CONFIRM_SLOT = 45;
const BRACKETS = [
  { upTo: BAND_2000, rateBps: 0 },
  { upTo: BAND_6000, rateBps: 500 },
  { upTo: BAND_12000, rateBps: 1000 },
  { upTo: null, rateBps: 2000 },
];

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

function coins(minor) {
  const neg = minor < 0;
  const abs = Math.abs(Math.trunc(minor));
  const whole = Math.floor(abs / UNIT);
  const frac = abs % UNIT;
  let text = String(whole);
  if (frac !== 0) text += `.${String(frac).padStart(2, "0").replace(/0+$/, "")}`;
  return (neg ? "-" : "") + text;
}

function majorFixed(minor) {
  const neg = minor < 0;
  const abs = Math.abs(Math.trunc(minor));
  const body = `${Math.floor(abs / UNIT)}.${String(abs % UNIT).padStart(2, "0")}`;
  return `${neg ? "-" : "+"}${body}`;
}

function grantAmount(minor) {
  if (minor % UNIT === 0) return String(minor / UNIT);
  const abs = Math.abs(minor);
  return `${minor < 0 ? "-" : ""}${Math.floor(abs / UNIT)}.${String(abs % UNIT).padStart(2, "0")}`;
}

function floorBps(amount, rateBps) {
  if (amount <= 0 || rateBps <= 0) return 0;
  return Math.floor((amount * rateBps) / 10_000);
}

function cumulativeTax(totalGrossMinor) {
  if (totalGrossMinor < 0) throw new Error("negative jobs amount");
  if (totalGrossMinor === 0) return 0;
  let tax = 0;
  let bandLo = 0;
  for (const bracket of BRACKETS) {
    const open = bracket.upTo == null;
    const bandHi = open ? totalGrossMinor : bracket.upTo;
    const sliceEnd = open ? totalGrossMinor : Math.min(totalGrossMinor, bandHi);
    if (sliceEnd > bandLo) tax += floorBps(sliceEnd - bandLo, bracket.rateBps);
    if (open || bandHi >= totalGrossMinor) break;
    bandLo = bandHi;
  }
  if (tax > totalGrossMinor) throw new Error(`tax ${tax} exceeds gross ${totalGrossMinor}`);
  return tax;
}

function taxOnPayout(grossBefore, payoutMinor) {
  if (grossBefore < 0 || payoutMinor < 0) throw new Error("negative jobs amount");
  if (payoutMinor === 0) return 0;
  const end = grossBefore + payoutMinor;
  const tax = cumulativeTax(end) - cumulativeTax(grossBefore);
  if (tax > payoutMinor) throw new Error(`tax ${tax} exceeds payout ${payoutMinor}`);
  return tax;
}

function treasuryOnDelta(taxBefore, taxDelta) {
  if (taxBefore < 0 || taxDelta < 0) throw new Error("negative jobs tax");
  if (taxDelta === 0) return { treasury: 0, burn: 0 };
  const treasury = floorBps(taxBefore + taxDelta, 5_000) - floorBps(taxBefore, 5_000);
  return { treasury, burn: taxDelta - treasury };
}

function splitTax(taxMinor) {
  const treasury = floorBps(taxMinor, 5_000);
  return { treasury, burn: taxMinor - treasury };
}

function flatTax(priceMinor, percent = 2) {
  if (priceMinor <= 0 || percent <= 0) return 0;
  return Math.floor((priceMinor * percent) / 100);
}

function assertSpecTable() {
  const first = taxOnPayout(0, GRANT_600);
  const firstSplit = treasuryOnDelta(0, first);
  if (first !== 0 || firstSplit.treasury !== 0 || firstSplit.burn !== 0) {
    throw new Error(`zero-day 600 table drifted tax=${first} treasury=${firstSplit.treasury} burn=${firstSplit.burn}`);
  }
  if (taxOnPayout(BAND_2000, 100 * UNIT) !== 500) throw new Error("100 coins above 2000 drifted");
  if (taxOnPayout(BAND_6000, 100 * UNIT) !== 1_000) throw new Error("100 coins above 6000 drifted");
  if (taxOnPayout(BAND_12000, 100 * UNIT) !== 2_000) throw new Error("100 coins above 12000 drifted");
  if (treasuryOnDelta(1, 1).treasury !== 1) throw new Error("cumulative treasury delta drifted");
  const shop = flatTax(SHOP_PRICE);
  const shopSplit = splitTax(shop);
  if (shop !== 200 || shopSplit.treasury !== 100 || shopSplit.burn !== 100) {
    throw new Error("shop 100.00 table drifted");
  }
}

function isFiveNotice(line) {
  return line.includes("2000") && line.includes("税 5%") && line.includes("超えた");
}

function isTenNotice(line) {
  return line.includes("6000") && line.includes("税 10%") && line.includes("超えた");
}

function isTwentyNotice(line) {
  return line.includes("12000") && line.includes("税 20%") && line.includes("超えた");
}

function tokyoDayKey(now = new Date()) {
  const shifted = new Date(now.getTime() + 9 * 60 * 60 * 1000);
  let year = shifted.getUTCFullYear();
  let month = shifted.getUTCMonth();
  let day = shifted.getUTCDate();
  if (shifted.getUTCHours() < 2) {
    const prev = new Date(Date.UTC(year, month, day) - 24 * 60 * 60 * 1000);
    year = prev.getUTCFullYear();
    month = prev.getUTCMonth();
    day = prev.getUTCDate();
  }
  return `${year}-${String(month + 1).padStart(2, "0")}-${String(day).padStart(2, "0")}`;
}

function offlineUuid(name) {
  const hash = crypto.createHash("md5").update(`OfflinePlayer:${name}`, "utf8").digest();
  hash[6] = (hash[6] & 0x0f) | 0x30;
  hash[8] = (hash[8] & 0x3f) | 0x80;
  const hex = hash.toString("hex");
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

function accountId(uuid) {
  return `player:${uuid}:fugu_coin`;
}

function passed(text) {
  return /passed|成功/i.test(text) && !/failed|失敗/i.test(text);
}

function readNewLog() {
  const file = process.env.FUGU_LOG;
  if (!file) throw new Error("FUGU_LOG is not set");
  const offset = Number(process.env.FUGU_LOG_OFFSET || 0);
  const stat = fs.statSync(file);
  const start = Number.isFinite(offset) && offset > 0 && offset < stat.size ? offset : 0;
  const fd = fs.openSync(file, "r");
  try {
    const buf = Buffer.alloc(stat.size - start);
    fs.readSync(fd, buf, 0, buf.length, start);
    return buf.toString("utf8");
  } finally {
    fs.closeSync(fd);
  }
}

function dbFile(serverHome) {
  return path.join(serverHome, "plugins", "FuguCore", "fugu-core.db");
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
  const py = path.join(os.tmpdir(), `fugu-tax-sql-${process.pid}.py`);
  fs.writeFileSync(py, script, "utf8");
  const uriPath = db.replaceAll("\\", "/");
  let last = "sql failed";
  for (let attempt = 1; attempt <= 3; attempt += 1) {
    const res = spawnSync("python", [py, uriPath, sql, JSON.stringify(params || [])], {
      encoding: "utf8",
      windowsHide: true,
    });
    if (res.status === 0) return JSON.parse(res.stdout || "[]");
    last = (res.stderr || res.stdout || "sql failed").trim().slice(0, 400);
    if (!/locked|busy/i.test(last) || attempt === 3) break;
  }
  throw new Error(last);
}

function countItem(bot, name) {
  return bot.inventory
    .items()
    .filter((item) => item && item.name === name)
    .reduce((sum, item) => sum + item.count, 0);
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

function vec(bot, x, y, z) {
  const Position = bot.entity.position.constructor;
  return new Position(x, y, z);
}

export async function run(ctx) {
  assertSpecTable();
  const serverHome = process.env.FUGU_SERVER;
  if (!serverHome) throw new Error("FUGU_SERVER is not set");
  const folder = path.basename(serverHome.replace(/[\\/]+$/, ""));
  if (serverHome.includes("コピー") || serverHome.includes("26.2 - ") || !(folder === "26.2" || /^slot-[1-9]\d*$/.test(folder))) {
    throw new Error(`refusing server path ${serverHome}`);
  }
  const database = dbFile(serverHome);
  const dayKey = tokyoDayKey();
  const bots = {};
  const chats = {};
  const uuids = {};
  const lastCmd = new Map();
  const placed = [];
  let platform = null;
  let chest = null;
  let sign = null;
  let shopReady = false;
  let forceload = null;

  function track(x, y, z) {
    placed.push({ x, y, z });
  }

  function chatOf(bot) {
    return chats[bot.username];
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

  async function command(bot, text, pred, timeout = 20_000) {
    await pause(bot);
    const heard = pred ? ctx.bots.waitMessage(bot, (line) => pred(strip(line)), timeout) : null;
    bot.chat(text);
    return heard ? strip(await heard) : "";
  }

  function attachChat(bot) {
    const lines = [];
    const onMsg = (message) => lines.push(strip(message));
    bot.on("messagestr", onMsg);
    chats[bot.username] = {
      lines,
      stop() {
        bot.removeListener("messagestr", onMsg);
      },
    };
  }

  async function until(label, pred, timeoutMs) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      const value = pred();
      if (value) return value;
      await ctx.sleep(250);
    }
    throw new Error(`${label} timed out`);
  }

  function readRows(ids) {
    const unique = [...new Set(ids)];
    if (unique.length === 0) return [];
    const marks = unique.map(() => "?").join(", ");
    return sqlJson(
      database,
      `SELECT account_id, balance_minor FROM balance_projections WHERE currency_id = 'fugu_coin' AND account_id IN (${marks})`,
      unique
    );
  }

  function moneyMap(ids) {
    const map = new Map();
    for (const id of ids) map.set(id, 0);
    for (const row of readRows(ids)) map.set(String(row.account_id), Number(row.balance_minor));
    return map;
  }

  function playerBalance(uuid) {
    return moneyMap([accountId(uuid), TREASURY, SOURCE, SINK]).get(accountId(uuid)) || 0;
  }

  function snapshot(uuidList) {
    const ids = [...uuidList.map(accountId), TREASURY, SOURCE, SINK];
    const map = moneyMap(ids);
    return {
      at: map,
      player(uuid) {
        return map.get(accountId(uuid)) || 0;
      },
      treasury: map.get(TREASURY) || 0,
      source: map.get(SOURCE) || 0,
      sink: map.get(SINK) || 0,
    };
  }

  function readIncome(uuid) {
    const rows = sqlJson(
      database,
      "SELECT day_key, gross_minor, tax_minor FROM jobs_daily_income WHERE player_id = ? ORDER BY day_key DESC LIMIT 5",
      [uuid]
    );
    const today = rows.find((row) => String(row.day_key) === dayKey);
    return {
      gross: today ? Number(today.gross_minor) : 0,
      tax: today ? Number(today.tax_minor) : 0,
      recent: rows.map((row) => `${row.day_key}:${row.gross_minor}/${row.tax_minor}`).join(","),
    };
  }

  function chooseUuid(bot) {
    const fromBot = String(bot.uuid || "").toLowerCase();
    const offline = offlineUuid(bot.username);
    const candidates = [];
    if (/^[0-9a-f-]{36}$/.test(fromBot)) candidates.push(fromBot);
    if (!candidates.includes(offline)) candidates.push(offline);
    const map = moneyMap(candidates.map(accountId));
    const withMoney = candidates.filter((id) => (map.get(accountId(id)) || 0) !== 0);
    const chosen = withMoney[0] || candidates[0];
    if (candidates.length > 1 && fromBot && fromBot !== offline) {
      ctx.note(`${bot.username} uuid bot=${fromBot} offline=${offline} using=${chosen}`);
    }
    return chosen;
  }

  async function waitPos(bot, x, y, z) {
    const deadline = Date.now() + 15_000;
    while (Date.now() < deadline) {
      const pos = bot.entity && bot.entity.position;
      if (pos && Math.abs(pos.x - x) < 3 && Math.abs(pos.y - y) < 5 && Math.abs(pos.z - z) < 3) return pos;
      await ctx.sleep(200);
    }
    throw new Error(`${bot.username} did not arrive near ${x} ${y} ${z}`);
  }

  async function leftClick(bot, block, mode) {
    await bot.lookAt(block.position.offset(0.5, 0.5, 0.5), true);
    await ctx.sleep(250);
    if (mode === "dig") {
      let digError = "";
      const digging = bot.dig(block, true).catch((err) => {
        digError = err && err.message ? err.message : String(err);
      });
      await ctx.sleep(250);
      try {
        bot.stopDigging();
      } catch (err) {
        digError = digError || err.message;
      }
      await Promise.race([digging, ctx.sleep(800)]);
      if (digError) ctx.note(`dig ${bot.username}: ${digError}`);
      return;
    }
    const sequence = ((bot._taxDigSeq || 0) + 1) & 65535;
    bot._taxDigSeq = sequence;
    try {
      bot.swingArm();
    } catch (err) {
      ctx.note(`swing ${bot.username}: ${err.message}`);
    }
    try {
      bot._client.write("block_dig", {
        status: 0,
        location: block.position,
        face: 1,
        sequence,
      });
      bot._client.write("block_dig", {
        status: 1,
        location: block.position,
        face: 1,
        sequence,
      });
    } catch (err) {
      ctx.note(`block_dig ${bot.username}: ${err.message}`);
    }
  }

  async function grantSettled(bot, payoutMinor, amountText) {
    const uuid = uuids[bot.username];
    const beforeMoney = snapshot([uuid]);
    const beforeRow = readIncome(uuid);
    const tax = taxOnPayout(beforeRow.gross, payoutMinor);
    const wantNet = payoutMinor - tax;
    const parts = treasuryOnDelta(beforeRow.tax, tax);
    const wantSource = wantNet + parts.treasury;
    const afterGross = beforeRow.gross + payoutMinor;
    const afterTax = beforeRow.tax + tax;
    const wantFive = beforeRow.gross <= BAND_2000 && afterGross > BAND_2000;
    const wantTen = beforeRow.gross <= BAND_6000 && afterGross > BAND_6000;
    const wantTwenty = beforeRow.gross <= BAND_12000 && afterGross > BAND_12000;
    const mark = chatOf(bot).lines.length;
    const reply = await rcon(`fugujobs grant ${bot.username} ${amountText}`);
    ctx.note(`grant ${bot.username} ${amountText}: ${reply.slice(0, 180)}`);
    if (!reply.includes("通します") || !reply.includes(bot.username)) {
      throw new Error(`grant refused: ${reply}`);
    }
    let settled;
    try {
      settled = await until(
        `grant ${amountText} settle`,
        () => {
          const now = snapshot([uuid]);
          const row = readIncome(uuid);
          const dp = now.player(uuid) - beforeMoney.player(uuid);
          const dt = now.treasury - beforeMoney.treasury;
          const dSource = beforeMoney.source - now.source;
          const ds = now.sink - beforeMoney.sink;
          if (
            dp === wantNet
            && dt === parts.treasury
            && dSource === wantSource
            && ds === 0
            && row.gross === afterGross
            && row.tax === afterTax
          ) {
            return { now, row, dp, dt, dSource, ds };
          }
          return null;
        },
        20_000
      );
    } catch (err) {
      const now = snapshot([uuid]);
      const row = readIncome(uuid);
      throw new Error(
        `${err.message}; want player ${wantNet} treasury ${parts.treasury} source ${wantSource} sink 0 gross ${afterGross} tax ${afterTax}; `
          + `got player ${now.player(uuid) - beforeMoney.player(uuid)} treasury ${now.treasury - beforeMoney.treasury} source ${beforeMoney.source - now.source} sink ${now.sink - beforeMoney.sink} `
          + `gross ${row.gross} tax ${row.tax} recent=${row.recent || "none"}`
      );
    }
    if (wantFive || wantTen || wantTwenty) {
      try {
        await until(
          `grant ${amountText} notice`,
          () => {
            const fresh = chatOf(bot).lines.slice(mark);
            if (wantFive && !fresh.some(isFiveNotice)) return null;
            if (wantTen && !fresh.some(isTenNotice)) return null;
            if (wantTwenty && !fresh.some(isTwentyNotice)) return null;
            return fresh;
          },
          10_000
        );
      } catch (err) {
        const fresh = chatOf(bot).lines.slice(mark);
        throw new Error(`${err.message}; chat=${fresh.slice(-8).join(" | ").slice(0, 500)}`);
      }
    } else {
      await ctx.sleep(1_500);
    }
    const fresh = chatOf(bot).lines.slice(mark);
    const fiveLines = fresh.filter(isFiveNotice);
    const tenLines = fresh.filter(isTenNotice);
    const twentyLines = fresh.filter(isTwentyNotice);
    const five = fiveLines.length;
    const ten = tenLines.length;
    const twenty = twentyLines.length;
    if (five !== (wantFive ? 1 : 0) || ten !== (wantTen ? 1 : 0) || twenty !== (wantTwenty ? 1 : 0)) {
      throw new Error(
        `notices 5%=${five} want ${wantFive ? 1 : 0}, 10%=${ten} want ${wantTen ? 1 : 0}, 20%=${twenty} want ${wantTwenty ? 1 : 0}; chat=${fresh.slice(-8).join(" | ").slice(0, 500)}`
      );
    }
    if (wantFive && !fiveLines[0].includes("今日の Jobs 収入が 2000 ふぐコインを超えた。ここから税 5%")) {
      throw new Error(`5% notice wording: ${fiveLines[0]}`);
    }
    if (wantTen && !tenLines[0].includes("今日の Jobs 収入が 6000 ふぐコインを超えた。ここから税 10%")) {
      throw new Error(`10% notice wording: ${tenLines[0]}`);
    }
    if (wantTwenty && !twentyLines[0].includes("今日の Jobs 収入が 12000 ふぐコインを超えた。ここから税 20%")) {
      throw new Error(`20% notice wording: ${twentyLines[0]}`);
    }
    const zeroDay = beforeRow.gross === 0 && payoutMinor === GRANT_600;
    const summary =
      `${zeroDay ? "zero-day " : `prior gross ${coins(beforeRow.gross)} `}`
      + `player ${majorFixed(settled.dp)} treasury ${majorFixed(settled.dt)} source ${majorFixed(settled.dSource)} sink ${majorFixed(settled.ds)} `
      + `jobs ${coins(beforeRow.gross)}->${coins(afterGross)} tax ${coins(beforeRow.tax)}->${coins(afterTax)} `
      + `notice5=${five} notice10=${ten} notice20=${twenty}`;
    return { summary, fresh, wantFive, wantTen, wantTwenty, beforeGross: beforeRow.gross, afterGross, afterTax, tax, parts };
  }

  async function signText(block) {
    const paths = [
      `data get block ${block.x} ${block.y} ${block.z} front_text.messages[3]`,
      `data get block ${block.x} ${block.y} ${block.z} front_text`,
      `data get block ${block.x} ${block.y} ${block.z}`,
    ];
    const parts = [];
    for (const cmd of paths) {
      const reply = await rcon(cmd);
      parts.push(reply);
      if (reply.includes("fugubot2")) return reply;
    }
    throw new Error(`sign line 4 missing fugubot2: ${parts.join(" || ").slice(0, 700)}`);
  }

  async function findSign(origin) {
    const faces = [
      [1, 0],
      [-1, 0],
      [0, 1],
      [0, -1],
    ];
    for (const [dx, dz] of faces) {
      const block = { x: origin.x + dx, y: origin.y, z: origin.z + dz };
      const reply = await rcon(
        `execute in minecraft:overworld if block ${block.x} ${block.y} ${block.z} minecraft:oak_wall_sign`
      );
      if (passed(reply)) return block;
    }
    return null;
  }

  try {
    await ctx.step(
      "verify server plugins V11",
      async () => {
        let version = await rcon("version");
        for (let i = 0; i < 10 && /Checking version/i.test(version) && !/Paper/i.test(version); i++) {
          await ctx.sleep(1_000);
          version = await rcon("version");
        }
        ctx.note(`version: ${version.replace(/\s+/g, " ").slice(0, 300)}`);
        if (!/Paper/i.test(version)) throw new Error(`version is not Paper: ${version.slice(0, 200)}`);
        let logText = readNewLog();
        const waitFor = [
          /ViaVersion/i,
          /FuguCore enabled/,
          /FuguJobsBridge enabled/,
          /FuguSignShop enabled/,
          /FuguTrade enabled/,
          /FuguAuction enabled/,
        ];
        const readyBy = Date.now() + 30_000;
        while (Date.now() < readyBy && !waitFor.every((re) => re.test(logText))) {
          await ctx.sleep(500);
          logText = readNewLog();
        }
        if (!/ViaVersion/i.test(logText)) throw new Error("this run's log has no ViaVersion");
        if (/migration failed|FuguCore failed to start/i.test(logText)) {
          throw new Error("FuguCore failed during startup");
        }
        const core = logText.match(/FuguCore enabled db=\S+/)?.[0];
        const jobs = logText.match(/FuguJobsBridge enabled[^\r\n]*/)?.[0];
        const shop = logText.match(/FuguSignShop enabled[^\r\n]*/)?.[0];
        const trade = logText.match(/FuguTrade enabled[^\r\n]*/)?.[0];
        const auction = logText.match(/FuguAuction enabled[^\r\n]*/)?.[0];
        for (const [label, line] of [
          ["FuguCore", core],
          ["FuguJobsBridge", jobs],
          ["FuguSignShop", shop],
          ["FuguTrade", trade],
          ["FuguAuction", auction],
        ]) {
          if (!line) throw new Error(`${label} enable line missing`);
        }
        if (!/scale=2\b/.test(jobs) || !/tax=true/.test(jobs) || !/treasuryBps=5000/.test(jobs)) {
          throw new Error(`jobs tax config: ${jobs}`);
        }
        if (!/tax=2%/.test(shop)) throw new Error(`sign shop tax: ${shop}`);
        if (!/tax=2%/.test(trade)) throw new Error(`trade tax: ${trade}`);
        const plugins = await rcon("plugins");
        for (const name of ["FuguCore", "FuguJobsBridge", "FuguSignShop", "FuguTrade", "FuguAuction"]) {
          if (!plugins.includes(name)) throw new Error(`plugins list missing ${name}`);
        }
        const versions = sqlJson(
          database,
          "SELECT version, description FROM schema_history WHERE version >= 11 ORDER BY version",
          []
        );
        const v11 = versions.find((row) => Number(row.version) === 11);
        if (!v11 || !String(v11.description).includes("jobs_daily_income")) {
          throw new Error(`schema_history missing V11 jobs_daily_income: ${JSON.stringify(versions)}`);
        }
        ctx.note(
          "jobs_daily_income is read-only here (mode=ro). Paper holds the writer, so today's row is not deleted; grants assert marginal deltas."
        );
        ctx.note(`dayKey=${dayKey} schema=${versions.map((row) => `${row.version}:${row.description}`).join(",")}`);
        const folderNote = /26\.2/.test(version) || /26\.2/.test(logText) ? "26.2 in version or log" : "folder 26.2; version text has no 26.2 literal";
        return `${folderNote}; ${jobs.match(/tax=true treasuryBps=5000/)[0]}; shop ${shop.match(/tax=2%/)[0]}; trade ${trade.match(/tax=2%/)[0]}; V11 ${v11.description}`;
      },
      45_000
    );

    await ctx.step(
      "join three bots",
      async () => {
        for (const name of ["fugubot1", "fugubot2", "fugubot3"]) {
          const bot = await ctx.bots.join(name, 90_000);
          bot.physicsEnabled = false;
          bots[name] = bot;
          attachChat(bot);
          await rcon(`gamemode survival ${name}`);
          await rcon(`effect give ${name} minecraft:slow_falling 1000000 0 true`);
          await rcon(`effect give ${name} minecraft:resistance 1000000 4 true`);
          uuids[name] = chooseUuid(bot);
          const version = bot.version == null ? "" : String(bot.version);
          ctx.note(`${name} version=${version} protocol=${bot.protocolVersion ?? "?"} uuid=${uuids[name]}`);
          if (version !== "26.1") throw new Error(`${name} joined as ${version || "unknown"}, want 26.1 via Via`);
        }
        await ctx.sleep(1_000);
        const income = readIncome(uuids.fugubot1);
        ctx.note(
          `fugubot1 today ${dayKey} gross=${coins(income.gross)} tax=${coins(income.tax)} recent=${income.recent || "none"}`
        );
        return `fugubot1..3 as 26.1; fugubot1 jobs gross=${coins(income.gross)} tax=${coins(income.tax)}`;
      },
      200_000
    );

    let jobsShot = false;
    async function shotJobs(label) {
      if (jobsShot) return;
      jobsShot = true;
      await ctx.shot(bots.fugubot1, label);
    }

    await ctx.step(
      "jobs grant 600",
      async () => {
        const result = await grantSettled(bots.fugubot1, GRANT_600, "600");
        if (result.wantFive || result.wantTen) await shotJobs("ジョブズ税のお知らせ");
        ctx.note(`grant 600 chat: ${result.fresh.slice(-6).join(" | ").slice(0, 500)}`);
        return result.summary;
      },
      40_000
    );

    await ctx.step(
      "tax command",
      async () => {
        const uuid = uuids.fugubot1;
        const row = readIncome(uuid);
        if (row.gross <= 0) throw new Error(`today's jobs row is empty after the grant (${row.recent || "none"})`);
        const mark = chatOf(bots.fugubot1).lines.length;
        await command(bots.fugubot1, "/tax", (text) => text.includes("今日の税（Jobs）") || text.includes("読めませんでした"));
        await until(
          "/tax lines",
          () => {
            const text = chatOf(bots.fugubot1).lines.slice(mark).join("\n");
            if (text.includes("読めませんでした")) return text;
            if (text.includes("今日の税（Jobs）") && text.includes("リセットまで") && text.includes("東京 02:00")) return text;
            return null;
          },
          8_000
        );
        const text = chatOf(bots.fugubot1).lines.slice(mark).join("\n");
        if (text.includes("読めませんでした")) throw new Error(text.slice(0, 300));
        const grossLine = `Jobs 収入  ${coins(row.gross)} ふぐコイン`;
        const taxLine = `今日の税  ${coins(row.tax)} ふぐコイン`;
        if (!text.includes(grossLine)) throw new Error(`missing ${grossLine}; saw ${text.slice(0, 400)}`);
        if (!text.includes(taxLine)) throw new Error(`missing ${taxLine}; saw ${text.slice(0, 400)}`);
        if (row.gross > BAND_12000) {
          if (!text.includes("税 20% の段階です")) throw new Error(`missing top band; saw ${text.slice(0, 400)}`);
        } else if (row.gross > BAND_6000) {
          if (!text.includes("次の段階（税 20%）")) throw new Error(`missing 20% next stage; saw ${text.slice(0, 400)}`);
        } else if (row.gross > BAND_2000) {
          if (!text.includes("次の段階（税 10%）")) throw new Error(`missing 10% next stage; saw ${text.slice(0, 400)}`);
        } else if (!text.includes("次の段階（税 5%）")) {
          throw new Error(`missing 5% next stage; saw ${text.slice(0, 400)}`);
        }
        return `${grossLine}; ${taxLine}`;
      },
      30_000
    );

    await ctx.step(
      "jobs grant 600 again",
      async () => {
        const result = await grantSettled(bots.fugubot1, GRANT_600, "600");
        if (result.beforeGross + GRANT_600 <= BAND_2000 && (result.wantFive || result.wantTen || result.wantTwenty)) {
          throw new Error(`second 600 crossed a bracket from ${coins(result.beforeGross)}: ${result.summary}`);
        }
        if (result.wantFive || result.wantTen || result.wantTwenty) await shotJobs("ジョブズ税のお知らせ");
        ctx.note(`second grant chat: ${result.fresh.slice(-6).join(" | ").slice(0, 500)}`);
        return `${result.summary}; bracket notice not repeated unless this grant crossed`;
      },
      40_000
    );

    await ctx.step(
      "jobs cross 12000",
      async () => {
        const uuid = uuids.fugubot1;
        const before = readIncome(uuid);
        let payout = TOP_SLICE;
        let label = "100";
        if (before.gross <= BAND_12000) {
          payout = BAND_12000 - before.gross + TOP_SLICE;
          label = grantAmount(payout);
        } else {
          ctx.note(
            `fugubot1 gross ${coins(before.gross)} is already past 12000, so this grant stays in the 20% band and must not repeat the notice`
          );
        }
        const result = await grantSettled(bots.fugubot1, payout, label);
        if (before.gross <= BAND_2000 && !result.wantFive) {
          throw new Error(`crossing grant did not count as a 2000 cross: ${result.summary}`);
        }
        if (before.gross <= BAND_6000 && !result.wantTen) {
          throw new Error(`crossing grant did not count as a 6000 cross: ${result.summary}`);
        }
        if (before.gross <= BAND_12000 && !result.wantTwenty) {
          throw new Error(`crossing grant did not count as a 12000 cross: ${result.summary}`);
        }
        if (result.wantTwenty) await shotJobs("ジョブズ税のお知らせ");
        if (!jobsShot) await shotJobs("ジョブズ税");
        ctx.note(`cross grant ${label} chat: ${result.fresh.slice(-6).join(" | ").slice(0, 500)}`);
        if (result.afterGross > BAND_12000) {
          const mark = chatOf(bots.fugubot1).lines.length;
          await command(bots.fugubot1, "/tax", (text) => text.includes("今日の税（Jobs）") || text.includes("読めませんでした"));
          await until(
            "/tax lines after cross",
            () => {
              const body = chatOf(bots.fugubot1).lines.slice(mark).join("\n");
              if (body.includes("読めませんでした")) return body;
              if (body.includes("今日の税（Jobs）") && body.includes("リセットまで") && body.includes("東京 02:00")) return body;
              return null;
            },
            8_000
          );
          const text = chatOf(bots.fugubot1).lines.slice(mark).join("\n");
          if (!text.includes("税 20% の段階です")) {
            throw new Error(`missing 20% stage after the cross; saw ${text.slice(0, 400)}`);
          }
        }
        return result.summary;
      },
      70_000
    );

    await ctx.step(
      "sign shop 2%",
      async () => {
        const buyerId = uuids.fugubot3;
        const ownerId = uuids.fugubot2;
        const buyerBal = playerBalance(buyerId);
        if (buyerBal < SHOP_PRICE) {
          ctx.note(
            `fugubot3 has ${coins(buyerBal)}; funding with fugujobs grant 200 because /fugu reward is 1.00 per player command and console cannot name a target`
          );
          const funded = await grantSettled(bots.fugubot3, 200 * UNIT, "200");
          ctx.note(`buyer fund ${funded.summary}`);
        } else {
          ctx.note(`fugubot3 already has ${coins(buyerBal)}`);
        }

        const spots = [
          [27000, 200, 27000],
          [27000, 160, 27000],
          [28000, 200, 28000],
          [29000, 180, 29000],
        ];
        let spot = null;
        for (const [x, y, z] of spots) {
          await rcon(`execute in minecraft:overworld run forceload add ${x} ${z}`);
          forceload = { x, z };
          await ctx.sleep(400);
          const below = await rcon(`execute in minecraft:overworld if block ${x} ${y - 1} ${z} minecraft:air`);
          const feet = await rcon(`execute in minecraft:overworld if block ${x} ${y} ${z} minecraft:air`);
          const east = await rcon(`execute in minecraft:overworld if block ${x + 2} ${y} ${z} minecraft:air`);
          ctx.note(`shop spot ${x} ${y} ${z}: ${below} | ${feet} | ${east}`);
          if ([below, feet, east].every(passed)) {
            spot = { x, y, z };
            break;
          }
          await rcon(`execute in minecraft:overworld run forceload remove ${x} ${z}`);
          forceload = null;
        }
        if (!spot) throw new Error("no clear spot for the sign shop");
        platform = { x1: spot.x - 3, y: spot.y - 1, z1: spot.z - 3, x2: spot.x + 3, z2: spot.z + 3 };
        const filled = await rcon(
          `execute in minecraft:overworld run fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:stone`
        );
        ctx.note(`platform: ${filled.slice(0, 160)}`);
        chest = { x: spot.x, y: spot.y, z: spot.z };
        const placedChest = await rcon(
          `execute in minecraft:overworld run setblock ${chest.x} ${chest.y} ${chest.z} minecraft:chest`
        );
        if (!/Changed the block/i.test(placedChest)) throw new Error(`chest setblock failed: ${placedChest}`);
        track(chest.x, chest.y, chest.z);
        await ctx.sleep(200);
        const stocked = await rcon(
          `item replace block ${chest.x} ${chest.y} ${chest.z} container.0 with minecraft:emerald 1`
        );
        const stockCheck = await rcon(
          `execute in minecraft:overworld if items block ${chest.x} ${chest.y} ${chest.z} container.0 minecraft:emerald`
        );
        ctx.note(`stock: ${stocked.slice(0, 160)} | ${stockCheck.slice(0, 120)}`);
        if (!passed(stockCheck)) throw new Error(`chest has no emerald: ${stocked} | ${stockCheck}`);
        await rcon("clear fugubot2");
        const handed = await rcon("item replace entity fugubot2 weapon.mainhand with minecraft:emerald 1");
        ctx.note(`hand: ${handed.slice(0, 160)}`);

        const stands = [
          [2, 0],
          [-2, 0],
          [0, 2],
          [0, -2],
        ];
        let created = "";
        for (const [dx, dz] of stands) {
          const sx = chest.x + dx;
          const sz = chest.z + dz;
          await rcon(`execute in minecraft:overworld run tp fugubot2 ${sx + 0.5} ${chest.y} ${sz + 0.5}`);
          await waitPos(bots.fugubot2, sx + 0.5, chest.y, sz + 0.5);
          const look = vec(bots.fugubot2, chest.x + 0.5, chest.y + 0.5, chest.z + 0.5);
          await bots.fugubot2.lookAt(look, true);
          await ctx.sleep(400);
          created = await command(
            bots.fugubot2,
            "/fugushop create 100 販売",
            (text) => /店を作成しました|見てください|手に持って|空きがありません|既に店|価格が不正|モードは/.test(text)
          );
          ctx.note(`create from ${sx} ${sz}: ${created.slice(0, 240)}`);
          if (created.includes("店を作成しました")) break;
          if (created.includes("既に店")) {
            await command(bots.fugubot2, "/fugushop remove", (text) => /削除しました|見つかりません|見てください/.test(text));
          }
        }
        if (!created.includes("店を作成しました")) throw new Error(`shop create failed: ${created}`);
        shopReady = true;
        sign = await findSign(chest);
        if (!sign) throw new Error("oak wall sign was not placed beside the chest");
        track(sign.x, sign.y, sign.z);
        const createdSign = await signText(sign);
        ctx.note(`sign after create: ${createdSign.slice(0, 240)}`);
        const itemName = (created.match(/商品=(.+)$/) || [])[1] || "";
        ctx.note(`shop item=${itemName || "unknown"}`);

        const dx = chest.x - sign.x;
        const dz = chest.z - sign.z;
        const bx = chest.x + (dx === 0 ? 0 : Math.sign(dx) * 2);
        const bz = chest.z + (dz === 0 ? 0 : Math.sign(dz) * 2);
        await rcon("clear fugubot3");
        await rcon(`execute in minecraft:overworld run tp fugubot3 ${bx + 0.5} ${chest.y} ${bz + 0.5}`);
        await waitPos(bots.fugubot3, bx + 0.5, chest.y, bz + 0.5);
        const block = await until(
          "shop chest chunk",
          () => {
            const found = bots.fugubot3.blockAt(vec(bots.fugubot3, chest.x, chest.y, chest.z));
            return found && found.name.includes("chest") ? found : null;
          },
          10_000
        );
        const before = snapshot([buyerId, ownerId]);
        const buyerMark = chatOf(bots.fugubot3).lines.length;
        const ownerMark = chatOf(bots.fugubot2).lines.length;
        const buyerLines = () => chatOf(bots.fugubot3).lines.slice(buyerMark);
        const failShop = (line) => /在庫がありません|残高が足りません|購入できません|決済エラー|価格が不正|自分の店では取引できません|経済が ACTIVE|FuguCore が利用できません/.test(line);
        await leftClick(bots.fugubot3, block, "packet");
        let bought = null;
        try {
          bought = await until(
            "shop buy chat",
            () => {
              const lines = buyerLines();
              const boughtLine = lines.find((line) => line.includes("購入:"));
              if (boughtLine) return boughtLine;
              const bad = lines.find(failShop);
              if (bad) throw new Error(bad);
              return null;
            },
            20_000
          );
        } catch (err) {
          const lines = buyerLines();
          if (lines.some((line) => line.includes("購入:") || line.includes("購入中") || failShop(line))) throw err;
          ctx.note(`packet click had no shop chat (${err.message}); retrying with dig`);
          await leftClick(bots.fugubot3, block, "dig");
          bought = await until(
            "shop buy chat retry",
            () => {
              const retryLines = buyerLines();
              const boughtLine = retryLines.find((line) => line.includes("購入:"));
              if (boughtLine) return boughtLine;
              const bad = retryLines.find(failShop);
              if (bad) throw new Error(bad);
              return null;
            },
            15_000
          );
        }
        let sold;
        try {
          sold = await until(
            "shop sale chat",
            () => chatOf(bots.fugubot2).lines.slice(ownerMark).find((line) => line.includes("売上:")),
            8_000
          );
        } catch (err) {
          const ownerLines = chatOf(bots.fugubot2).lines.slice(ownerMark).slice(-6).join(" | ");
          throw new Error(`${err.message}; owner chat=${ownerLines.slice(0, 400)}; buyer=${bought}`);
        }
        if (!bought.includes("100.00")) throw new Error(`buyer line missing price: ${bought}`);
        if (bought.includes("税")) {
          throw new Error(`buyer 購入 line includes a tax sentence (${bought}); TAX-COPY keeps that on 売上 only`);
        }
        if (!sold.includes("（税 2%: 2.00）") || !sold.includes("98.00")) {
          throw new Error(`owner line: ${sold}`);
        }
        const destination = chatOf(bots.fugubot2)
          .lines.slice(ownerMark)
          .find((line) => line.includes("税の半分は国庫へ、半分は消える"));
        if (!destination) {
          const ownerLines = chatOf(bots.fugubot2).lines.slice(ownerMark).slice(-6).join(" | ");
          throw new Error(`owner missing tax destination; chat=${ownerLines.slice(0, 400)}`);
        }
        if (itemName && (!bought.includes(itemName) || !sold.includes(itemName))) {
          throw new Error(`item ${itemName} missing; buyer=${bought} owner=${sold}`);
        }
        let after;
        try {
          after = await until(
            "shop balances",
            () => {
              const now = snapshot([buyerId, ownerId]);
              const buyerDelta = now.player(buyerId) - before.player(buyerId);
              const ownerDelta = now.player(ownerId) - before.player(ownerId);
              const treasuryDelta = now.treasury - before.treasury;
              const sinkDelta = now.sink - before.sink;
              if (buyerDelta === -SHOP_PRICE && ownerDelta === 9_800 && treasuryDelta === 100 && sinkDelta === 100) {
                return { buyerDelta, ownerDelta, treasuryDelta, sinkDelta };
              }
              return null;
            },
            15_000
          );
        } catch (err) {
          const now = snapshot([buyerId, ownerId]);
          throw new Error(
            `${err.message}; buyer ${majorFixed(now.player(buyerId) - before.player(buyerId))} `
              + `owner ${majorFixed(now.player(ownerId) - before.player(ownerId))} `
              + `treasury ${majorFixed(now.treasury - before.treasury)} sink ${majorFixed(now.sink - before.sink)} `
              + `(want -100.00 / +98.00 / +1.00 / +1.00)`
          );
        }
        const emeraldDeadline = Date.now() + 8_000;
        let emeralds = 0;
        while (Date.now() < emeraldDeadline) {
          emeralds = countItem(bots.fugubot3, "emerald");
          if (emeralds >= 1) break;
          await ctx.sleep(200);
        }
        const held = await rcon("execute if items entity fugubot3 inventory.* minecraft:emerald");
        const hotbar = await rcon("execute if items entity fugubot3 hotbar.* minecraft:emerald");
        if (emeralds < 1 && !passed(held) && !passed(hotbar)) {
          throw new Error(`buyer did not receive emerald client=${emeralds} ${held} | ${hotbar}`);
        }
        const afterSign = await signText(sign);
        ctx.note(`sign after sale: ${afterSign.slice(0, 240)}`);
        await rcon(`execute in minecraft:overworld run tp fugubot3 ${chest.x + 0.5} ${chest.y + 6} ${chest.z + 0.5}`);
        const faceX = Math.sign(sign.x - chest.x);
        const faceZ = Math.sign(sign.z - chest.z);
        await rcon(
          `execute in minecraft:overworld run tp fugubot2 ${sign.x + faceX * 2 + 0.5} ${chest.y} ${sign.z + faceZ * 2 + 0.5}`
        );
        await ctx.sleep(400);
        try {
          await bots.fugubot2.lookAt(vec(bots.fugubot2, sign.x + 0.5, sign.y + 0.5, sign.z + 0.5), true);
        } catch (err) {
          ctx.note(`shop look: ${err.message}`);
        }
        await ctx.sleep(300);
        await ctx.shot(bots.fugubot2, "看板店");
        return `buyer ${majorFixed(after.buyerDelta)} owner ${majorFixed(after.ownerDelta)} treasury ${majorFixed(after.treasuryDelta)} sink ${majorFixed(after.sinkDelta)}; ${bought} | ${sold}`;
      },
      180_000
    );

    await ctx.step(
      "trade 100 coins",
      async () => {
        const offerId = uuids.fugubot1;
        const recvId = uuids.fugubot2;
        if (playerBalance(offerId) < TRADE_OFFER) {
          throw new Error(
            `fugubot1 has ${coins(playerBalance(offerId))}, need 100.00 to offer. The jobs grants should have left at least that.`
          );
        }
        for (const name of ["fugubot1", "fugubot2"]) {
          const stuck = chatOf(bots[name]).lines.some((line) => /未完了の取引|すでに別の取引/.test(line));
          if (!stuck) continue;
          const line = await command(
            bots[name],
            "/trade cancel",
            (text) => /キャンセルしました|取引中ではありません/.test(text)
          );
          ctx.note(`cancel leftover ${name}: ${line}`);
        }
        const before = snapshot([offerId, recvId]);
        const open1 = new Promise((resolve, reject) => {
          const timer = setTimeout(() => reject(new Error("fugubot1 trade window timeout")), 15_000);
          const onOpen = (window) => {
            const title = windowTitle(window);
            if (!title.includes("取引")) return;
            clearTimeout(timer);
            bots.fugubot1.removeListener("windowOpen", onOpen);
            resolve(window);
          };
          bots.fugubot1.on("windowOpen", onOpen);
        });
        const open2 = new Promise((resolve, reject) => {
          const timer = setTimeout(() => reject(new Error("fugubot2 trade window timeout")), 15_000);
          const onOpen = (window) => {
            const title = windowTitle(window);
            if (!title.includes("取引")) return;
            clearTimeout(timer);
            bots.fugubot2.removeListener("windowOpen", onOpen);
            resolve(window);
          };
          bots.fugubot2.on("windowOpen", onOpen);
        });
        open1.catch(() => {});
        open2.catch(() => {});
        const started = await command(
          bots.fugubot1,
          "/trade fugubot2",
          (text) => /取引を開始|すでに別の取引|相手は別の取引|オフライン|自分自身/.test(text)
        );
        if (!started.includes("取引を開始")) throw new Error(started);
        await open1;
        await open2;
        await ctx.sleep(700);
        const offerMark = chatOf(bots.fugubot1).lines.length;
        try {
          await bots.fugubot1.clickWindow(PLUS_100_SLOT, 0, 0);
        } catch (err) {
          ctx.note(`plus100 click: ${err.message}`);
        }
        const offered = await until(
          "trade amount",
          () =>
            chatOf(bots.fugubot1)
              .lines.slice(offerMark)
              .find((line) => line.includes("出すコイン:") || line.includes("残高不足") || line.includes("上限超過")),
          12_000
        );
        if (!offered.includes("出すコイン:") || !offered.includes("100.00")) {
          throw new Error(`amount was not set: ${offered}`);
        }
        const confirmMark = chatOf(bots.fugubot1).lines.length;
        const confirmMark2 = chatOf(bots.fugubot2).lines.length;
        try {
          await bots.fugubot1.clickWindow(CONFIRM_SLOT, 0, 0);
        } catch (err) {
          ctx.note(`confirm1: ${err.message}`);
        }
        await ctx.sleep(400);
        try {
          await bots.fugubot2.clickWindow(CONFIRM_SLOT, 0, 0);
        } catch (err) {
          ctx.note(`confirm2: ${err.message}`);
        }
        try {
          await until(
            "both confirmed",
            () =>
              chatOf(bots.fugubot1).lines.slice(confirmMark).some((line) => line.includes("双方確認"))
              || chatOf(bots.fugubot2).lines.slice(confirmMark2).some((line) => line.includes("双方確認")),
            12_000
          );
        } catch (err) {
          const left = chatOf(bots.fugubot1).lines.slice(confirmMark).slice(-4).join(" | ");
          const right = chatOf(bots.fugubot2).lines.slice(confirmMark2).slice(-4).join(" | ");
          throw new Error(`${err.message}; fugubot1=${left} fugubot2=${right}`);
        }
        await ctx.sleep(3_400);
        const finalMark1 = chatOf(bots.fugubot1).lines.length;
        const finalMark2 = chatOf(bots.fugubot2).lines.length;
        try {
          await bots.fugubot1.clickWindow(CONFIRM_SLOT, 0, 0);
        } catch (err) {
          ctx.note(`final1: ${err.message}`);
        }
        await ctx.sleep(400);
        try {
          await bots.fugubot2.clickWindow(CONFIRM_SLOT, 0, 0);
        } catch (err) {
          ctx.note(`final2: ${err.message}`);
        }
        const early = [...chatOf(bots.fugubot1).lines.slice(finalMark1), ...chatOf(bots.fugubot2).lines.slice(finalMark2)].find(
          (line) => line.includes("最終確認まで")
        );
        if (early) {
          const wait = Number((early.match(/最終確認まで\s+([0-9.]+)/) || [])[1] || 1);
          ctx.note(`final early: ${early}`);
          await ctx.sleep(Math.ceil(wait * 1000) + 400);
          try {
            await bots.fugubot1.clickWindow(CONFIRM_SLOT, 0, 0);
          } catch (err) {
            ctx.note(`final1 retry: ${err.message}`);
          }
          await ctx.sleep(400);
          try {
            await bots.fugubot2.clickWindow(CONFIRM_SLOT, 0, 0);
          } catch (err) {
            ctx.note(`final2 retry: ${err.message}`);
          }
        }
        const result = await until(
          "trade result",
          () =>
            chatOf(bots.fugubot2)
              .lines.slice(finalMark2)
              .find((line) => line.includes("取引成立") || line.includes("取引失敗"))
            || chatOf(bots.fugubot1)
              .lines.slice(finalMark1)
              .find((line) => line.includes("取引成立") || line.includes("取引失敗")),
          20_000
        );
        if (!result.includes("取引成立") || !result.includes("（半分は国庫へ）")) {
          throw new Error(result);
        }
        if (!result.includes("2.00") || !result.includes("0.00")) {
          throw new Error(`tax split missing from result: ${result}`);
        }
        let after;
        try {
          after = await until(
            "trade balances",
            () => {
              const now = snapshot([offerId, recvId]);
              const offerDelta = now.player(offerId) - before.player(offerId);
              const recvDelta = now.player(recvId) - before.player(recvId);
              const treasuryDelta = now.treasury - before.treasury;
              const sinkDelta = now.sink - before.sink;
              if (offerDelta === -TRADE_OFFER && recvDelta === 9_800 && treasuryDelta === 100 && sinkDelta === 100) {
                return { offerDelta, recvDelta, treasuryDelta, sinkDelta };
              }
              return null;
            },
            15_000
          );
        } catch (err) {
          const now = snapshot([offerId, recvId]);
          throw new Error(
            `${err.message}; offer ${majorFixed(now.player(offerId) - before.player(offerId))} `
              + `receiver ${majorFixed(now.player(recvId) - before.player(recvId))} `
              + `treasury ${majorFixed(now.treasury - before.treasury)} sink ${majorFixed(now.sink - before.sink)} `
              + `(want -100.00 / +98.00 / +1.00 / +1.00); result=${result}`
          );
        }
        await ctx.shot(bots.fugubot2, "取引結果");
        return `offer ${majorFixed(after.offerDelta)} receiver ${majorFixed(after.recvDelta)} treasury ${majorFixed(after.treasuryDelta)} sink ${majorFixed(after.sinkDelta)}; ${result}`;
      },
      90_000
    );
  } finally {
    try {
      if (bots.fugubot1) {
        await command(bots.fugubot1, "/trade cancel", (text) => /キャンセルしました|取引中ではありません/.test(text)).catch(
          (err) => ctx.note(`trade cancel: ${err.message}`)
        );
      }
    } catch (err) {
      ctx.note(`trade cancel: ${err.message}`);
    }
    if (shopReady && bots.fugubot2 && chest) {
      try {
        await rcon(`execute in minecraft:overworld run tp fugubot2 ${chest.x + 2.5} ${chest.y} ${chest.z + 0.5}`);
        await ctx.sleep(500);
        if (bots.fugubot2.entity) {
          await bots.fugubot2.lookAt(vec(bots.fugubot2, chest.x + 0.5, chest.y + 0.5, chest.z + 0.5), true);
        }
        const removed = await command(
          bots.fugubot2,
          "/fugushop remove",
          (text) => /削除しました|見つかりません|見てください/.test(text)
        );
        ctx.note(`shop remove: ${removed.slice(0, 180)}`);
      } catch (err) {
        ctx.note(`shop remove failed: ${err.message}`);
      }
    }
    try {
      if (forceload) {
        await ctx.rcon.command(
          `execute in minecraft:overworld run forceload add ${forceload.x} ${forceload.z}`
        );
        await ctx.sleep(300);
      }
      if (chest) {
        await ctx.rcon.command(
          `execute in minecraft:overworld positioned ${chest.x} ${chest.y} ${chest.z} run kill @e[type=minecraft:item_display,distance=..4]`
        );
        await ctx.rcon.command(
          `execute in minecraft:overworld positioned ${chest.x} ${chest.y} ${chest.z} run kill @e[type=minecraft:text_display,distance=..4]`
        );
      }
      for (const block of placed) {
        await ctx.rcon.command(
          `execute in minecraft:overworld run setblock ${block.x} ${block.y} ${block.z} minecraft:air`
        );
      }
      if (platform) {
        await ctx.rcon.command(
          `execute in minecraft:overworld run fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:air`
        );
      }
      if (forceload) {
        await ctx.rcon.command(
          `execute in minecraft:overworld run forceload remove ${forceload.x} ${forceload.z}`
        );
      }
    } catch (err) {
      ctx.note(`block cleanup failed: ${err.message}`);
    }
    for (const name of ["fugubot1", "fugubot2", "fugubot3"]) {
      try {
        await ctx.rcon.command(`effect clear ${name}`);
        await ctx.rcon.command(`gamemode survival ${name}`);
      } catch (err) {
        ctx.note(`reset ${name}: ${err.message}`);
      }
    }
    for (const chat of Object.values(chats)) {
      try {
        chat.stop();
      } catch {
        // already detached
      }
    }
  }
}
