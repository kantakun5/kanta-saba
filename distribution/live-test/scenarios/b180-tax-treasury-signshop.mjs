// B-180 E2E live test:
// 1. /tax & /treasury visibility (treasury balance, goal progress gauge, /trade 0% summary)
// 2. Zero-inflation /treasury 1-C redemptions: dividend, Jobs cashback boost, event grant, history
// 3. Sign-shop Quick Create GUI (/fugushop create no-args -> preset 100 -> confirm -> auto sign)
// 4. Sign-shop Remote Purchase via /fugushop gui from 80+ blocks away (uniform 2% tax) + Right-Click coords + Own-Shop Manage GUI
// 5. Zero Fugu/Via errors

import crypto from "node:crypto";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { spawnSync } from "node:child_process";

export const budgetMs = 8 * 60 * 1000;

const COMMAND_GAP_MS = 11_000;
const UNIT = 100;
const SHOP_PRICE = 100 * UNIT;
const TREASURY_ID = "00000000-0000-0000-0000-000000000001";
const TREASURY = `player:${TREASURY_ID}:fugu_coin`;
const SOURCE = "system:source";
const SINK = "system:sink";
const QUICK_PRESET_100_SLOT = 20;
const QUICK_CONFIRM_SLOT = 26;

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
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

function sqlJson(db, sql, params) {
  const script = [
    "import sqlite3, json, sys, time",
    "db, sql, params = sys.argv[1], sys.argv[2], json.loads(sys.argv[3])",
    'uri = "file:" + db + "?mode=ro"',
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
    "        if 'locked' not in str(err) and 'busy' not in str(err): raise",
    "        time.sleep(0.25)",
    "else:",
    "    raise SystemExit('sqlite busy')",
    "",
  ].join("\n");
  const py = path.join(os.tmpdir(), `fugu-b180-sql-${process.pid}.py`);
  fs.writeFileSync(py, script, "utf8");
  const uriPath = db.replaceAll("\\", "/");
  const res = spawnSync("python", [py, uriPath, sql, JSON.stringify(params || [])], {
    encoding: "utf8",
    windowsHide: true,
  });
  if (res.status !== 0) throw new Error((res.stderr || res.stdout || "sql failed").trim().slice(0, 400));
  return JSON.parse(res.stdout || "[]");
}

function windowTitle(window) {
  const title = window && window.title;
  if (title == null) return "";
  if (typeof title === "string") return strip(title);
  try {
    return strip(`${title.toString()} ${JSON.stringify(title)}`);
  } catch {
    return strip(String(title));
  }
}

function vec(bot, x, y, z) {
  const Position = bot.entity.position.constructor;
  return new Position(x, y, z);
}

function countItem(bot, name) {
  return bot.inventory
    .items()
    .filter((item) => item && item.name === name)
    .reduce((sum, item) => sum + item.count, 0);
}

export async function run(ctx) {
  const serverHome = process.env.FUGU_SERVER;
  if (!serverHome) throw new Error("FUGU_SERVER is not set");
  const folder = path.basename(serverHome.replace(/[\\/]+$/, ""));
  if (serverHome.includes("コピー") || serverHome.includes("26.2 - ") || !(folder === "26.2" || /^slot-[1-9]\d*$/.test(folder))) {
    throw new Error(`refusing server path ${serverHome}`);
  }
  const database = path.join(serverHome, "plugins", "FuguCore", "fugu-core.db");
  const bots = {};
  const chats = {};
  const uuids = {};
  const lastCmd = new Map();
  let forceload = null;
  let remoteForceload = null;
  let remotePad = null;
  let platform = null;
  let chest = null;
  let sign = null;
  let shopCreated = false;

  function chatOf(bot) {
    return chats[bot.username];
  }

  async function rcon(cmd) {
    return strip(await ctx.rcon.command(cmd));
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

  async function until(label, pred, timeoutMs) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      const v = pred();
      if (v) return v;
      await ctx.sleep(250);
    }
    throw new Error(`${label} timed out`);
  }

  function moneyMap(ids) {
    const unique = [...new Set(ids)];
    const marks = unique.map(() => "?").join(", ");
    const rows = sqlJson(
      database,
      `SELECT account_id, balance_minor FROM balance_projections WHERE currency_id = 'fugu_coin' AND account_id IN (${marks})`,
      unique
    );
    const map = new Map();
    for (const id of unique) map.set(id, 0);
    for (const r of rows) map.set(String(r.account_id), Number(r.balance_minor));
    return map;
  }

  function tokyoDayKey(now = new Date()) {
    const shifted = new Date(now.getTime() + 9 * 60 * 60 * 1000);
    let year = shifted.getUTCFullYear();
    let month = shifted.getUTCMonth();
    let day = shifted.getUTCDate();
    if (shifted.getUTCHours() < 2) {
      const prev = new Date(Date.UTC(year, month, day) - 86_400_000);
      year = prev.getUTCFullYear();
      month = prev.getUTCMonth();
      day = prev.getUTCDate();
    }
    return `${year}-${String(month + 1).padStart(2, "0")}-${String(day).padStart(2, "0")}`;
  }

  function jobsDailyRow(uuid) {
    const rows = sqlJson(
      database,
      "SELECT gross_minor, tax_minor FROM jobs_daily_income WHERE day_key = ? AND player_id = ?",
      [tokyoDayKey(), uuid]
    );
    if (!rows.length) return { gross: 0, tax: 0 };
    return { gross: Number(rows[0].gross_minor || 0), tax: Number(rows[0].tax_minor || 0) };
  }

  function jobsCumulativeTax(totalGross) {
    let tax = 0;
    const s1 = Math.min(totalGross, 15_000 * UNIT);
    const s2 = Math.max(0, Math.min(totalGross, 50_000 * UNIT) - 15_000 * UNIT);
    const s3 = Math.max(0, totalGross - 50_000 * UNIT);
    tax += Math.floor((s1 * 0) / 10_000);
    tax += Math.floor((s2 * 500) / 10_000);
    tax += Math.floor((s3 * 1_000) / 10_000);
    return tax;
  }

  function expectedJobsParts(daily, grantMinor) {
    const tax = jobsCumulativeTax(daily.gross + grantMinor) - jobsCumulativeTax(daily.gross);
    const treasury = Math.floor(((daily.tax + tax) * 5_000) / 10_000) - Math.floor((daily.tax * 5_000) / 10_000);
    return { net: grantMinor - tax, tax, treasury, burn: tax - treasury };
  }

  function slotLoreText(item) {
    if (!item) return "";
    try {
      return strip(JSON.stringify(item));
    } catch {
      return "";
    }
  }

  function snapshot(uuidList) {
    const ids = [...uuidList.map(accountId), TREASURY, SOURCE, SINK];
    const map = moneyMap(ids);
    return {
      player(u) {
        return map.get(accountId(u)) || 0;
      },
      treasury: map.get(TREASURY) || 0,
      source: map.get(SOURCE) || 0,
      sink: map.get(SINK) || 0,
    };
  }

  function attachChat(bot) {
    const lines = [];
    const onMsg = (m) => lines.push(strip(m));
    bot.on("messagestr", onMsg);
    chats[bot.username] = {
      lines,
      stop() {
        bot.removeListener("messagestr", onMsg);
      },
    };
  }

  async function waitPos(bot, x, y, z) {
    await until(
      `${bot.username} arrive`,
      () => {
        const p = bot.entity && bot.entity.position;
        return p && Math.abs(p.x - x) < 3 && Math.abs(p.y - y) < 5 && Math.abs(p.z - z) < 3 ? p : null;
      },
      15_000
    );
  }

  function waitWindow(bot, titleSubstr, timeoutMs = 15_000) {
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        bot.removeListener("windowOpen", onOpen);
        reject(new Error(`${bot.username} window '${titleSubstr}' timeout`));
      }, timeoutMs);
      const onOpen = (win) => {
        const t = windowTitle(win);
        if (!t.includes(titleSubstr)) return;
        clearTimeout(timer);
        bot.removeListener("windowOpen", onOpen);
        resolve(win);
      };
      bot.on("windowOpen", onOpen);
    });
  }

  async function findSign(origin) {
    for (const [dx, dz] of [[1, 0], [-1, 0], [0, 1], [0, -1]]) {
      const b = { x: origin.x + dx, y: origin.y, z: origin.z + dz };
      const rep = await rcon(`execute in minecraft:overworld if block ${b.x} ${b.y} ${b.z} minecraft:oak_wall_sign`);
      if (passed(rep)) return b;
    }
    return null;
  }

  try {
    await ctx.step("verify plugins & join bots", async () => {
      const logText = readNewLog();
      for (const re of [/FuguCore enabled/, /FuguJobsBridge enabled/, /FuguTrade enabled/, /FuguSignShop enabled/, /FuguCommandHub enabled/]) {
        if (!re.test(logText)) throw new Error(`missing plugin ready log: ${re}`);
      }
      for (const name of ["fugubot1", "fugubot2", "fugubot3"]) {
        const bot = await ctx.bots.join(name);
        bot.physicsEnabled = false;
        bots[name] = bot;
        attachChat(bot);
        await rcon(`gamemode survival ${name}`);
        await rcon(`effect give ${name} minecraft:slow_falling 1000000 0 true`);
        await rcon(`effect give ${name} minecraft:resistance 1000000 4 true`);
        uuids[name] = String(bot.uuid || offlineUuid(name)).toLowerCase();
      }
      await rcon("treasury boost stop");
      return `joined 3 bots: ${Object.keys(bots).join(",")}`;
    }, 60_000);

    await ctx.step("/tax and /treasury visibility", async () => {
      const m1 = chatOf(bots.fugubot1).lines.length;
      await command(bots.fugubot1, "/tax", (t) => t.includes("今日の税（Jobs）"));
      const taxBody = await until(
        "/tax full",
        () => {
          const s = chatOf(bots.fugubot1).lines.slice(m1).join("\n");
          return s.includes("今日の税（Jobs）") && s.includes("サーバー税率") && s.includes("/treasury") ? s : null;
        },
        10_000
      );
      if (!taxBody.includes("/trade 0%")) throw new Error(`/tax missing /trade 0%: ${taxBody}`);
      if (!taxBody.includes("国庫残高")) throw new Error(`/tax missing treasury balance: ${taxBody}`);

      const m2 = chatOf(bots.fugubot2).lines.length;
      await command(bots.fugubot2, "/treasury", (t) => t.includes("サーバー国庫"));
      const trBody = await until(
        "/treasury status",
        () => {
          const s = chatOf(bots.fugubot2).lines.slice(m2).join("\n");
          return s.includes("サーバー国庫") && s.includes("国庫残高") && s.includes("/trade 0%") ? s : null;
        },
        10_000
      );
      return `tax+treasury visibility OK (${trBody.split("\n").length} lines)`;
    }, 60_000);

    await ctx.step("zero-inflation /treasury dividend, boost cashback & event grant", async () => {
      const allIds = [uuids.fugubot1, uuids.fugubot2, uuids.fugubot3];
      let snap0 = snapshot(allIds);
      // Seed treasury via legitimate Jobs tax if treasury < 500 coins
      if (snap0.treasury < 50_000) {
        await rcon("fugujobs grant fugubot1 36000");
        await until(
          "seed treasury >= 500 coins",
          () => snapshot(allIds).treasury >= 50_000,
          20_000
        );
      }

      // 1) Dividend: 60 coins split equally among 3 online bots -> +20 each, treasury -60, source 0, sink 0
      const beforeDiv = snapshot(allIds);
      await rcon("treasury dividend 60");
      await until(
        "dividend settle",
        () => {
          const now = snapshot(allIds);
          const dt = now.treasury - beforeDiv.treasury;
          const d1 = now.player(uuids.fugubot1) - beforeDiv.player(uuids.fugubot1);
          const d2 = now.player(uuids.fugubot2) - beforeDiv.player(uuids.fugubot2);
          const d3 = now.player(uuids.fugubot3) - beforeDiv.player(uuids.fugubot3);
          const dSrc = beforeDiv.source - now.source;
          return dt === -6_000 && d1 === 2_000 && d2 === 2_000 && d3 === 2_000 && dSrc === 0;
        },
        15_000
      );

      // 2) Boost: 50 coin budget, +25%, 10 min -> Jobs grant fugubot2 40
      // Dynamically compute marginal Jobs tax from fugubot2's current jobs_daily_income; boost cashback = floor(net * 25%) strictly from treasury (zero mint).
      const daily2 = jobsDailyRow(uuids.fugubot2);
      const grantMinor = 4_000;
      const parts = expectedJobsParts(daily2, grantMinor);
      const expectedCashback = Math.floor((parts.net * 2_500) / 10_000);
      const expectedPlayerDelta = parts.net + expectedCashback;
      const expectedTreasuryDelta = parts.treasury - expectedCashback;
      const expectedSourceOut = parts.net + parts.treasury;
      const beforeBoost = snapshot(allIds);
      const boostChatMark = chatOf(bots.fugubot2).lines.length;
      await rcon("treasury boost 50 25 10");
      await until(
        "boost broadcast",
        () => chatOf(bots.fugubot2).lines.slice(boostChatMark).some((l) => l.includes("国庫ブースト") && l.includes("発動")),
        10_000
      );
      await rcon("fugujobs grant fugubot2 40");
      await until(
        "boost cashback settle",
        () => {
          const now = snapshot(allIds);
          const d2 = now.player(uuids.fugubot2) - beforeBoost.player(uuids.fugubot2);
          const dt = now.treasury - beforeBoost.treasury;
          const dSrc = beforeBoost.source - now.source;
          return d2 === expectedPlayerDelta && dt === expectedTreasuryDelta && dSrc === expectedSourceOut;
        },
        20_000
      );
      await rcon("treasury boost stop");

      // 3) Event Grant: 15 coins from treasury to fugubot3 (zero source mint)
      const beforeGrant = snapshot(allIds);
      await rcon("treasury grant fugubot3 15 B180テスト賞金");
      await until(
        "treasury grant settle",
        () => {
          const now = snapshot(allIds);
          const d3 = now.player(uuids.fugubot3) - beforeGrant.player(uuids.fugubot3);
          const dt = now.treasury - beforeGrant.treasury;
          const dSrc = beforeGrant.source - now.source;
          return d3 === 1_500 && dt === -1_500 && dSrc === 0;
        },
        15_000
      );

      // 4) History check
      const mh = chatOf(bots.fugubot3).lines.length;
      await command(bots.fugubot3, "/treasury history", (t) => t.includes("国庫還元履歴"));
      const hist = await until(
        "/treasury history",
        () => {
          const s = chatOf(bots.fugubot3).lines.slice(mh).join("\n");
          return s.includes("配当") && s.includes("ブースト") && s.includes("イベント還元") ? s : null;
        },
        10_000
      );
      return `dividend(-60/+20x3) + boost(+10 cashback, 0 mint) + grant(+15) + history OK (${hist.split("\n").length} lines)`;
    }, 90_000);

    await ctx.step("sign-shop Quick Create GUI (/fugushop create no-args)", async () => {
      const spot = { x: 27400, y: 200, z: 27400 };
      await rcon(`execute in minecraft:overworld run forceload add ${spot.x} ${spot.z}`);
      forceload = { x: spot.x, z: spot.z };
      await ctx.sleep(400);
      platform = { x1: spot.x - 3, y: spot.y - 1, z1: spot.z - 3, x2: spot.x + 3, z2: spot.z + 3 };
      await rcon(`execute in minecraft:overworld run fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:stone`);
      chest = { x: spot.x, y: spot.y, z: spot.z };
      await rcon(`execute in minecraft:overworld run setblock ${chest.x} ${chest.y} ${chest.z} minecraft:chest`);
      await rcon(`data merge block ${chest.x} ${chest.y} ${chest.z} {Items:[{Slot:0b,id:"minecraft:emerald",count:10}]}`);
      await rcon("clear fugubot2");
      await rcon("item replace entity fugubot2 hotbar.0 with minecraft:emerald 1");
      await rcon(`execute in minecraft:overworld run tp fugubot2 ${chest.x + 0.5} ${chest.y} ${chest.z + 2.5}`);
      await waitPos(bots.fugubot2, chest.x + 0.5, chest.y, chest.z + 2.5);
      bots.fugubot2.setQuickBarSlot(0);
      await bots.fugubot2.lookAt(vec(bots.fugubot2, chest.x + 0.5, chest.y + 0.5, chest.z + 0.5), true);
      await ctx.sleep(400);

      const createMark = chatOf(bots.fugubot2).lines.length;
      const winPromise = waitWindow(bots.fugubot2, "ワンタッチ出店", 15_000);
      await command(bots.fugubot2, "/fugushop create", null);
      const win = await winPromise;
      await ctx.sleep(400);
      // Click preset 100 coins (slot 20), then confirm (slot 26)
      await bots.fugubot2.clickWindow(QUICK_PRESET_100_SLOT, 0, 0);
      await ctx.sleep(350);
      await bots.fugubot2.clickWindow(QUICK_CONFIRM_SLOT, 0, 0);
      const createdMsg = await until(
        "quick create confirmed",
        () => chatOf(bots.fugubot2).lines.slice(createMark).find((l) => l.includes("店を作成しました")),
        15_000
      );
      shopCreated = true;
      sign = await findSign(chest);
      if (!sign) throw new Error("auto oak wall sign was not placed by Quick Create GUI");
      return `Quick Create GUI OK: ${createdMsg.slice(0, 140)}`;
    }, 90_000);

    await ctx.step("sign-shop Remote Purchase via /fugushop gui (80+ blocks away, uniform 2%) + Own Manage GUI", async () => {
      const buyerId = uuids.fugubot3;
      const ownerId = uuids.fugubot2;
      if (snapshot([buyerId]).player(buyerId) < SHOP_PRICE) {
        await rcon("fugujobs grant fugubot3 200");
        await until("buyer funded", () => snapshot([buyerId]).player(buyerId) >= SHOP_PRICE, 15_000);
      }
      await rcon("clear fugubot3");
      // Teleport buyer 80+ blocks away on a forceloaded temporary safe stone pad
      const rx = 27480;
      const ry = 200;
      const rz = 27480;
      await rcon(`execute in minecraft:overworld run forceload add ${rx} ${rz}`);
      remoteForceload = { x: rx, z: rz };
      await ctx.sleep(300);
      await rcon(`execute in minecraft:overworld run setblock ${rx} ${ry - 1} ${rz} minecraft:stone`);
      remotePad = { x: rx, y: ry - 1, z: rz };
      await rcon(`execute in minecraft:overworld run tp fugubot3 ${rx + 0.5} ${ry} ${rz + 0.5}`);
      await waitPos(bots.fugubot3, rx + 0.5, ry, rz + 0.5);

      const before = snapshot([buyerId, ownerId]);
      const buyerMark = chatOf(bots.fugubot3).lines.length;
      const ownerMark = chatOf(bots.fugubot2).lines.length;

      const browserPromise = waitWindow(bots.fugubot3, "看板店ブラウザー", 15_000);
      await command(bots.fugubot3, "/fugushop gui エメラルド", null);
      const win = await browserPromise;
      await ctx.sleep(400);

      let targetSlot = -1;
      let fallbackSlot = -1;
      for (let s = 9; s < 45; s++) {
        const it = win.slots[s];
        if (it && it.name === "emerald") {
          if (fallbackSlot < 0) fallbackSlot = s;
          if (slotLoreText(it).includes("fugubot2")) {
            targetSlot = s;
            break;
          }
        }
      }
      if (targetSlot < 0) targetSlot = fallbackSlot;
      if (targetSlot < 0) throw new Error("emerald shop icon not found in ShopBrowserGui");

      // Right-click prints coordinates (no purchase)
      await bots.fugubot3.clickWindow(targetSlot, 1, 0);
      await until(
        "right-click coords",
        () => chatOf(bots.fugubot3).lines.slice(buyerMark).some((l) => l.includes("座標:")),
        8_000
      );

      // Left-click executes remote purchase (uniform 2% tax)
      await bots.fugubot3.clickWindow(targetSlot, 0, 0);
      const boughtLine = await until(
        "remote buy chat",
        () => chatOf(bots.fugubot3).lines.slice(buyerMark).find((l) => l.includes("購入:")),
        20_000
      );
      const soldLine = await until(
        "remote owner sale chat",
        () => chatOf(bots.fugubot2).lines.slice(ownerMark).find((l) => l.includes("売上:")),
        10_000
      );
      if (!boughtLine.includes("100.00")) throw new Error(`remote buy price mismatch: ${boughtLine}`);
      if (!soldLine.includes("（税 2%: 2.00）") || !soldLine.includes("98.00")) {
        throw new Error(`remote owner tax mismatch: ${soldLine}`);
      }
      await until(
        "remote balances",
        () => {
          const now = snapshot([buyerId, ownerId]);
          return (
            now.player(buyerId) - before.player(buyerId) === -SHOP_PRICE
            && now.player(ownerId) - before.player(ownerId) === 9_800
            && now.treasury - before.treasury === 100
            && now.sink - before.sink === 100
          );
        },
        15_000
      );
      await until("buyer emerald delivered", () => countItem(bots.fugubot3, "emerald") >= 1, 10_000);

      // Owner opens /fugushop gui and left-clicks own shop -> opens Manage GUI, then 2-click deletes cleanly
      const ownerBrowserPromise = waitWindow(bots.fugubot2, "看板店ブラウザー", 15_000);
      await command(bots.fugubot2, "/fugushop gui エメラルド", null);
      const ownerWin = await ownerBrowserPromise;
      await ctx.sleep(400);
      let ownSlot = -1;
      let ownFallback = -1;
      for (let s = 9; s < 45; s++) {
        const it = ownerWin.slots[s];
        if (it && it.name === "emerald") {
          if (ownFallback < 0) ownFallback = s;
          if (slotLoreText(it).includes("fugubot2")) {
            ownSlot = s;
            break;
          }
        }
      }
      if (ownSlot < 0) ownSlot = ownFallback;
      if (ownSlot < 0) throw new Error("owner emerald shop icon not found in ShopBrowserGui");
      const managePromise = waitWindow(bots.fugubot2, "マイ看板店 管理", 15_000);
      await bots.fugubot2.clickWindow(ownSlot, 0, 0);
      await managePromise;
      await ctx.sleep(350);
      const delMark = chatOf(bots.fugubot2).lines.length;
      // Slot 8 = SLOT_DELETE (arm -> wait >= 300ms -> confirm)
      await bots.fugubot2.clickWindow(8, 0, 0);
      await ctx.sleep(450);
      await bots.fugubot2.clickWindow(8, 0, 0);
      await until(
        "manage GUI 2-click delete",
        () => chatOf(bots.fugubot2).lines.slice(delMark).some((l) => l.includes("看板店を削除しました")),
        15_000
      );
      shopCreated = false;
      return `Remote buy (-100/+98/+1T/+1S, >80m) + Right-click coords + Owner Manage GUI 2-click delete PASS`;
    }, 120_000);

    await ctx.step("zero Fugu/Via errors", async () => {
      const logText = readNewLog();
      const bad = logText
        .split(/\r?\n/)
        .filter((l) => /\[(ERROR|WARN)\].*(Fugu|Via)/i.test(l) || /Exception.*dev\.fugu/i.test(l))
        .filter((l) => !/Update checker|Checking version|read-only|legacy/i.test(l));
      const severeFugu = bad.filter((l) => /ERROR|SEVERE|Exception/i.test(l));
      if (severeFugu.length > 0) {
        throw new Error(`Fugu/Via severe errors: ${severeFugu.slice(0, 5).join(" || ")}`);
      }
      return "fuguOrViaSevere=0";
    }, 20_000);
  } finally {
    try {
      await rcon("treasury boost stop");
    } catch {}
    if (shopCreated && bots.fugubot2 && chest) {
      try {
        if (bots.fugubot2.currentWindow) bots.fugubot2.closeWindow(bots.fugubot2.currentWindow);
        await rcon(`execute in minecraft:overworld run tp fugubot2 ${chest.x + 0.5} ${chest.y} ${chest.z + 2.5}`);
        await ctx.sleep(300);
        await bots.fugubot2.lookAt(vec(bots.fugubot2, chest.x + 0.5, chest.y + 0.5, chest.z + 0.5), true);
        await command(bots.fugubot2, "/fugushop remove", (t) => t.includes("削除") || t.includes("見つかりません"), 12_000);
      } catch {}
    }
    if (chest) {
      try {
        await rcon(`execute in minecraft:overworld run kill @e[type=minecraft:item_display,x=${chest.x},y=${chest.y},z=${chest.z},distance=..8]`);
        await rcon(`execute in minecraft:overworld run kill @e[type=minecraft:text_display,x=${chest.x},y=${chest.y},z=${chest.z},distance=..8]`);
      } catch {}
    }
    if (sign) {
      try {
        await rcon(`execute in minecraft:overworld run setblock ${sign.x} ${sign.y} ${sign.z} minecraft:air`);
      } catch {}
    }
    if (chest) {
      try {
        await rcon(`execute in minecraft:overworld run setblock ${chest.x} ${chest.y} ${chest.z} minecraft:air`);
      } catch {}
    }
    if (platform) {
      try {
        await rcon(`execute in minecraft:overworld run fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:air`);
      } catch {}
    }
    if (remotePad) {
      try {
        await rcon(`execute in minecraft:overworld run setblock ${remotePad.x} ${remotePad.y} ${remotePad.z} minecraft:air`);
      } catch {}
    }
    if (remoteForceload) {
      try {
        await rcon(`execute in minecraft:overworld run forceload remove ${remoteForceload.x} ${remoteForceload.z}`);
      } catch {}
    }
    if (forceload) {
      try {
        await rcon(`execute in minecraft:overworld run forceload remove ${forceload.x} ${forceload.z}`);
      } catch {}
    }
    for (const c of Object.values(chats)) {
      try {
        c.stop();
      } catch {}
    }
  }
}
