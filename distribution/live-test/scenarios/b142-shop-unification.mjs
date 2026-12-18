// B-142 (Wave 2: fugu-server-shop -> fugu-villager-bridge 完全統合) 実機ライブ検証シナリオ
// 1. 起動＆対象プラグイン確認（FuguServerShop が存在しないこと、fuguViaErr === 0）
// 2. /fuguprice 移設（FuguCore）＆ FuguMinionBridge 独立稼働確認
// 3. 9人目旅商人ポッケ（general）スポーン・初回訪問解放・バッグ購入（100% SINK）＆空バッグ買取
// 4. 薬屋リラ（potion）遠隔オープン（/shop）＆極端ポーション13種購入（100% SINK）
// 5. /shop search 横断検索確認（ダイヤ・バックパック）
// 6. 闇市ザン（blackmarket）下段クリック買取（diamond +300.00 / villagerログ）＆極端ポーション・訓練かかし売却拒否

import crypto from "node:crypto";
import { spawnSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";

export const budgetMs = 9 * 60 * 1000;

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const COMMAND_GAP_MS = 11_000;

const BAR_SLOTS = 9;
const OFFSET_TAB_SELL = 5;
const SINK_ACCOUNT = "system:sink";

const EXPECTED_PLUGINS = [
  "FuguVillagerBridge",
  "FuguCore",
  "FuguMinionBridge",
  "FuguCommandHub",
  "FuguBags",
  "FuguPotions",
  "FuguCombat",
];

const SPOTS = [
  [33200, 200, 33200],
  [33200, 160, 33200],
  [34200, 200, 34200],
];

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

function passed(text) {
  return /passed|成功/i.test(strip(text));
}

function minorOf(text) {
  const match = strip(text).match(/([0-9]+)(?:\.([0-9]+))?/);
  if (!match) throw new Error(`no amount in: ${text}`);
  const whole = Number(match[1]);
  const frac = `${match[2] || ""}00`.slice(0, 2);
  return whole * 100 + Number(frac);
}

function offlineUuid(name) {
  const hash = crypto.createHash("md5").update(`OfflinePlayer:${name}`, "utf8").digest();
  hash[6] = (hash[6] & 0x0f) | 0x30;
  hash[8] = (hash[8] & 0x3f) | 0x80;
  const hex = hash.toString("hex");
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

function assertVerify(serverHome) {
  if (!serverHome) throw new Error("FUGU_SERVER is not set");
  const folder = path.basename(serverHome.replace(/[\\/]+$/, ""));
  if (
    serverHome.includes("コピー") ||
    serverHome.includes("26.2 - ") ||
    !(folder === "26.2" || /^slot-[1-9]\d*$/.test(folder) || /^b238-ephemeral(?:-[a-z0-9]+)+$/i.test(folder))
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
  const py = path.join(os.tmpdir(), `fugu-b142-sql-${process.pid}.py`);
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

function readNewLog() {
  const file = process.env.FUGU_LOG;
  if (!file) return "";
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

function countItem(bot, name) {
  return bot.inventory
    .items()
    .filter((item) => item && item.name === name)
    .reduce((sum, item) => sum + item.count, 0);
}

function vec(bot, x, y, z) {
  const Position = bot.entity.position.constructor;
  return new Position(x, y, z);
}

function textOf(value) {
  if (value == null) return "";
  if (typeof value === "string") return value;
  try {
    return JSON.stringify(value);
  } catch {
    return String(value);
  }
}

function itemBlob(item) {
  if (!item) return "";
  const parts = [item.name, textOf(item.displayName), textOf(item.customName), textOf(item.nbt)];
  if (item.components) parts.push(textOf(item.components));
  if (Array.isArray(item.lore)) parts.push(item.lore.map(textOf).join(" "));
  if (Array.isArray(item.customLore)) parts.push(item.customLore.map(textOf).join(" "));
  return strip(parts.join(" "));
}

function windowTitle(win) {
  const title = win && win.title;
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

function findTrader(bot, uuid) {
  const want = String(uuid || "").toLowerCase();
  return Object.values(bot.entities || {}).find(
    (entity) =>
      entity &&
      String(entity.uuid || "").toLowerCase() === want &&
      String(entity.name || "").includes("villager")
  );
}

function findBottomSlot(win, name) {
  const slots = win.slots || [];
  const bottomStart = Number.isFinite(win.inventoryStart)
    ? win.inventoryStart
    : Math.max(0, slots.length - 36);
  for (let i = bottomStart; i < slots.length; i += 1) {
    if (slots[i] && slots[i].name === name) return i;
  }
  return -1;
}

export async function run(ctx) {
  const serverHome = process.env.FUGU_SERVER;
  assertVerify(serverHome);
  const database = path.join(serverHome, "plugins", "FuguCore", "fugu-core.db");
  const lastCmd = new Map();
  const chats = new Map();
  let bot1 = null;
  let window = null;
  let platform = null;
  let forceload = null;
  let releaseOp = false;
  let cachedUuid = "";

  function query(sql, params) {
    return sqlJson(database, sql, params);
  }

  async function rcon(cmd) {
    return strip(await ctx.rcon.command(cmd));
  }

  function attachChat(bot) {
    const lines = [];
    const onMsg = (msg) => lines.push(strip(msg));
    bot.on("messagestr", onMsg);
    chats.set(bot.username, {
      lines,
      stop() {
        bot.removeListener("messagestr", onMsg);
      },
    });
  }

  function chatLines(bot) {
    return chats.get(bot.username)?.lines || [];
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
      const val = await pred();
      if (val) return val;
      await ctx.sleep(200);
    }
    throw new Error(`${label} timed out`);
  }

  function playerUuid() {
    if (cachedUuid) return cachedUuid;
    const fromBot = String((bot1 && bot1.uuid) || "").toLowerCase();
    const offline = offlineUuid(BOT1);
    const candidates = [];
    if (/^[0-9a-f-]{36}$/.test(fromBot)) candidates.push(fromBot);
    if (!candidates.includes(offline)) candidates.push(offline);
    const withMoney = candidates.filter((id) => accountMinor(`player:${id}:fugu_coin`) !== 0);
    cachedUuid = withMoney[0] || candidates[0];
    return cachedUuid;
  }

  function accountMinor(accountId) {
    const rows = query(
      "SELECT balance_minor FROM balance_projections WHERE currency_id = 'fugu_coin' AND account_id = ?",
      [accountId]
    );
    return rows.length ? Number(rows[0].balance_minor) : 0;
  }

  function balanceMinor() {
    return accountMinor(`player:${playerUuid()}:fugu_coin`);
  }

  function sinkMinor() {
    return accountMinor(SINK_ACCOUNT);
  }

  function maxTradeId() {
    const rows = query("SELECT COALESCE(MAX(id), 0) AS id FROM item_trade_log", []);
    return Number(rows[0].id);
  }

  function isUnlockedDb(traderId) {
    const rows = query(
      "SELECT trader_id FROM trader_player_unlock WHERE player_id = ? AND trader_id = ?",
      [playerUuid(), traderId]
    );
    return rows.length > 0;
  }

  async function untilAccountDelta(accountId, before, delta, ms = 12_000) {
    const deadline = Date.now() + ms;
    let now = before;
    while (Date.now() < deadline) {
      now = accountMinor(accountId);
      if (now - before === delta) return now;
      await ctx.sleep(250);
    }
    throw new Error(`account ${accountId} delta ${now - before} want ${delta}`);
  }

  async function ensureBalanceMinor(minMinor) {
    const current = balanceMinor();
    if (current >= minMinor) return current;
    const neededCoins = Math.ceil((minMinor - current) / 100) + 500;
    await rcon(`op ${BOT1}`);
    releaseOp = true;
    try {
      const ok = await command(
        bot1,
        `/fugu asyncreward ${neededCoins}`,
        (t) => t.includes("asyncreward OK") || t.includes("asyncreward 失敗"),
        20_000
      );
      if (!ok.includes("asyncreward OK")) {
        throw new Error(`asyncreward failed for ${BOT1}: ${ok}`);
      }
    } finally {
      await rcon(`deop ${BOT1}`);
      releaseOp = false;
    }
    return await untilAccountDelta(`player:${playerUuid()}:fugu_coin`, current, neededCoins * 100, 12_000);
  }

  async function waitPos(bot, x, y, z) {
    await until(
      `${bot.username} tp ${x} ${y} ${z}`,
      () => {
        const pos = bot.entity && bot.entity.position;
        return pos && Math.abs(pos.x - x) < 3 && Math.abs(pos.y - y) < 5 && Math.abs(pos.z - z) < 3;
      },
      15_000
    );
  }

  async function closeIfOpen(bot) {
    if (bot && bot.currentWindow) {
      try {
        await bot.closeWindow(bot.currentWindow);
      } catch {
        // already closed
      }
      await ctx.sleep(300);
    }
    window = null;
  }

  function waitWindowTitle(bot, titleSub, ms = 15_000) {
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        bot.removeListener("windowOpen", onOpen);
        reject(new Error(`window timeout waiting for '${titleSub}'`));
      }, ms);
      function onOpen(win) {
        const t = windowTitle(win);
        if (titleSub && !t.includes(titleSub)) return;
        clearTimeout(timer);
        bot.removeListener("windowOpen", onOpen);
        window = win;
        resolve(win);
      }
      bot.on("windowOpen", onOpen);
    });
  }

  async function openByChat(bot, chatText, titleSub) {
    await pause(bot);
    const pending = waitWindowTitle(bot, titleSub, 15_000);
    pending.catch(() => {});
    bot.chat(chatText);
    const win = await pending;
    await ctx.sleep(400);
    return win;
  }

  async function buyGuiSlot(slot) {
    const heardStart = ctx.bots.waitMessage(
      bot1,
      (line) => /購入中…|購入完了|失敗|残高が足りません|売り切れ|購入上限/.test(strip(line)),
      20_000
    );
    const mark = chatLines(bot1).length;
    await bot1.clickWindow(slot, 0, 0);
    const first = strip(await heardStart);
    if (!first.includes("購入中…")) {
      throw new Error(`purchase did not start at slot ${slot}: ${first}`);
    }
    const priceMatch = first.match(/@([0-9]+(?:\.[0-9]+)?)/);
    if (!priceMatch) throw new Error(`price missing in start msg: ${first}`);
    const priceMinor = minorOf(priceMatch[1]);
    const done = await until(
      "purchase completion chat",
      () => chatLines(bot1).slice(mark).find((l) => /購入完了|失敗|残高が足りません|売り切れ/.test(l)),
      20_000
    );
    if (!done.includes("購入完了")) {
      throw new Error(`purchase failed: ${done}`);
    }
    return { priceMinor, line: done };
  }

  try {
    // 1. 起動＆FuguServerShop 非存在確認
    await ctx.step(
      "起動＆FuguServerShop非存在確認",
      async () => {
        let version = await rcon("version");
        for (let i = 0; i < 10 && /Checking version/i.test(version) && !/Paper/i.test(version); i += 1) {
          await ctx.sleep(1_000);
          version = await rcon("version");
        }
        if (!/Paper/i.test(version)) {
          throw new Error(`version is not Paper: ${version.slice(0, 200)}`);
        }

        const pluginsReply = await rcon("plugins");
        const missing = EXPECTED_PLUGINS.filter((name) => !pluginsReply.includes(name));
        if (missing.length > 0) {
          throw new Error(`missing plugins: ${missing.join(", ")}; plugins=${pluginsReply}`);
        }
        if (pluginsReply.includes("FuguServerShop")) {
          throw new Error(`retired plugin FuguServerShop is still loaded: ${pluginsReply}`);
        }

        const logText = readNewLog();
        if (/migration failed|FuguCore failed to start/i.test(logText)) {
          throw new Error("FuguCore failed during startup");
        }
        const scan = ctx.log.scanErrors();
        if (scan.fuguOrViaCount > 0) {
          const sample = scan.lines.filter((l) => l.fuguOrVia).slice(0, 3).map((l) => l.text).join(" || ");
          throw new Error(`startup fugu/via errors: ${sample}`);
        }

        bot1 = await ctx.bots.join(BOT1, 90_000);
        bot1.physicsEnabled = false;
        attachChat(bot1);

        for (const name of [BOT1, BOT2]) {
          await rcon(`deop ${name}`);
        }
        await rcon(`gamemode survival ${BOT1}`);
        await rcon(`effect give ${BOT1} minecraft:slow_falling 1000000 0 true`);
        await rcon(`effect give ${BOT1} minecraft:resistance 1000000 4 true`);
        await rcon(`clear ${BOT1}`);
        await ctx.sleep(600);
        return `plugins OK (no FuguServerShop); fuguViaErr=${scan.fuguOrViaCount}; uuid=${playerUuid()}`;
      },
      180_000
    );

    // 2. /fuguprice 移設＆FuguMinionBridge 独立稼働確認
    await ctx.step(
      "/fuguprice移設＆FuguMinionBridge独立稼働",
      async () => {
        const priceReply = await rcon("fuguprice reset-to-table --all");
        ctx.note(`fuguprice -> ${priceReply}`);
        if (!priceReply.includes("値段表へ戻しました") || !priceReply.includes("まで止まります")) {
          throw new Error(`fuguprice reset-to-table failed: ${priceReply}`);
        }
        const rows = query(
          "SELECT price FROM price_oracle_catalog WHERE target_id = 'minecraft:diamond'",
          []
        );
        if (!rows.length || Number(rows[0].price) !== 375) {
          throw new Error(`unexpected diamond oracle price: ${JSON.stringify(rows)}`);
        }

        const minionReply = await rcon("minionsell run");
        ctx.note(`minionsell run -> ${minionReply}`);
        if (!minionReply) throw new Error("minionsell run returned empty output");
        if (/FuguServerShop|Unknown|権限|経済が ACTIVE|通貨スケール|売れません|ミニオンプラグイン|Exception|Error/i.test(minionReply)) {
          throw new Error(`minionsell run error: ${minionReply}`);
        }
        return `fuguprice OK (diamond=375); minionsell=${minionReply}`;
      },
      45_000
    );

    // 3. 9人目旅商人ポッケ（general）スポーン・訪問解放・バッグ購入（100% SINK）＆空バッグ買取
    await ctx.step(
      "旅商人ポッケ訪問解放＆バッグ購入＋空バッグ買取",
      async () => {
        let spot = null;
        for (const [x, y, z] of SPOTS) {
          await rcon(`execute in minecraft:overworld run forceload add ${x} ${z}`);
          forceload = { x, z };
          await ctx.sleep(400);
          const below = await rcon(`execute in minecraft:overworld if block ${x} ${y - 1} ${z} minecraft:air`);
          const feet = await rcon(`execute in minecraft:overworld if block ${x} ${y} ${z} minecraft:air`);
          if (passed(below) && passed(feet)) {
            spot = { x, y, z };
            break;
          }
          await rcon(`execute in minecraft:overworld run forceload remove ${x} ${z}`);
          forceload = null;
        }
        if (!spot) throw new Error("no clear spot for general trader platform");

        platform = { x1: spot.x - 2, y: spot.y - 1, z1: spot.z - 2, x2: spot.x + 5, z2: spot.z + 2 };
        await rcon(
          `execute in minecraft:overworld run fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:stone`
        );
        await rcon(
          `execute in minecraft:overworld positioned ${spot.x + 2} ${spot.y} ${spot.z} run kill @e[type=minecraft:villager,distance=..16]`
        );
        await rcon(`execute in minecraft:overworld run tp ${BOT1} ${spot.x + 0.5} ${spot.y} ${spot.z + 0.5}`);
        await waitPos(bot1, spot.x + 0.5, spot.y, spot.z + 0.5);

        await ensureBalanceMinor(3_000_000);
        await rcon("fuguvillager restock");
        for (const tid of ["general", "potion", "blackmarket"]) {
          await rcon(`fuguvillager represet ${BOT1} ${tid}`);
        }
        await rcon(`clear ${BOT1}`);
        await until("bot1 inv cleared", () => countItem(bot1, "bundle") === 0, 10_000);

        const spawned = await rcon(
          `fuguvillager spawn general world ${spot.x + 3.5} ${spot.y} ${spot.z + 0.5}`
        );
        if (!spawned.includes("スポーンしました")) {
          throw new Error(`spawn general failed: ${spawned}`);
        }
        const traderUuid = (spawned.match(/uuid=([0-9a-fA-F-]{36})/) || [])[1];
        if (!traderUuid) throw new Error(`missing general uuid: ${spawned}`);
        const trader = await until("general trader entity", () => findTrader(bot1, traderUuid), 10_000);
        await bot1.lookAt(trader.position.offset(0, 1, 0), true);
        await ctx.sleep(300);

        const wasUnlocked = isUnlockedDb("general");
        const chatMark = chatLines(bot1).length;
        const openPromise = waitWindowTitle(bot1, "ポッケ", 15_000);
        openPromise.catch(() => {});
        await bot1.activateEntity(trader);
        const buyWin = await openPromise;
        await ctx.sleep(400);

        if (!wasUnlocked) {
          const unlockChat = await until(
            "first-visit unlock message",
            () => chatLines(bot1).slice(chatMark).find((l) => l.includes("/shop から遠隔利用できるようになりました")),
            10_000
          );
          ctx.note(`unlock chat -> ${unlockChat}`);
        } else {
          ctx.note("general already unlocked in DB from prior run; verified unlocked state");
        }
        if (!isUnlockedDb("general")) {
          throw new Error("trader_player_unlock missing general after NPC right-click");
        }

        const containerEnd = buyWin.inventoryStart ?? buyWin.slots.length - 36;
        const barBase = containerEnd - BAR_SLOTS;
        let bagSlot = -1;
        for (let i = 0; i < barBase; i += 1) {
          const s = buyWin.slots[i];
          if (s && s.name === "bundle" && !itemBlob(s).includes("アンコモン") && itemBlob(s).includes("コモン")) {
            bagSlot = i;
            break;
          }
        }
        if (bagSlot < 0) {
          throw new Error("COMMON backpack slot not found in general BUY GUI");
        }

        const beforeBuyBal = balanceMinor();
        const beforeSink = sinkMinor();
        const buyRes = await buyGuiSlot(bagSlot);
        if (buyRes.priceMinor !== 2_500_000) {
          throw new Error(`COMMON bag price=${buyRes.priceMinor} (want 2500000)`);
        }
        await untilAccountDelta(`player:${playerUuid()}:fugu_coin`, beforeBuyBal, -2_500_000);
        await untilAccountDelta(SINK_ACCOUNT, beforeSink, 2_500_000);
        await until("COMMON bag in inventory", () => countItem(bot1, "bundle") === 1, 10_000);
        await ctx.shot(bot1, "general-bag-buy");

        // 売却タブへ切替え、下段インベントリから空バッグ売却（80% = +20,000.00）
        const sellTabSlot = barBase + OFFSET_TAB_SELL;
        const sellOpen = waitWindowTitle(bot1, "ポッケ", 15_000);
        sellOpen.catch(() => {});
        await bot1.clickWindow(sellTabSlot, 0, 0);
        const sellWin = await sellOpen;
        await ctx.sleep(400);

        const bagBottomSlot = findBottomSlot(sellWin, "bundle");
        if (bagBottomSlot < 0) {
          throw new Error("empty bag bundle not found in general SELL bottom inventory");
        }
        const beforeSellBal = balanceMinor();
        const sellHeard = ctx.bots.waitMessage(
          bot1,
          (line) => /売却:|買い取れません/.test(strip(line)),
          20_000
        );
        await bot1.clickWindow(bagBottomSlot, 0, 0);
        const sellMsg = strip(await sellHeard);
        ctx.note(`general bag sell -> ${sellMsg}`);
        if (!sellMsg.includes("売却:") || !sellMsg.includes("+20000.00")) {
          throw new Error(`expected +20000.00 empty bag sale, got: ${sellMsg}`);
        }
        await untilAccountDelta(`player:${playerUuid()}:fugu_coin`, beforeSellBal, 2_000_000);
        await until("bag removed after sell", () => countItem(bot1, "bundle") === 0, 10_000);
        await ctx.shot(bot1, "general-bag-sell");
        await closeIfOpen(bot1);
        return `general unlocked=${!wasUnlocked ? "new" : "existing"}; bag buy -25000 (SINK +25000); empty bag sell +20000`;
      },
      150_000
    );

    // 4. 薬屋リラ（potion）遠隔オープン＆極端ポーション13種購入（100% SINK）
    await ctx.step(
      "薬屋リラ遠隔オープン＆極端ポーション13種購入",
      async () => {
        const unlockReply = await rcon(`fuguvillager unlock ${BOT1} potion`);
        ctx.note(`unlock potion -> ${unlockReply}`);
        if (!unlockReply.includes("リラ") || !unlockReply.includes("解放")) {
          throw new Error(`unlock potion unexpected: ${unlockReply}`);
        }

        const hubWin = await openByChat(bot1, "/shop", "トレーダーショップ一覧");
        await ctx.shot(bot1, "shop-hub");

        let potionCardSlot = -1;
        for (let i = 0; i < 18; i += 1) {
          const s = hubWin.slots[i];
          if (s && s.name === "brewing_stand") {
            potionCardSlot = i;
            break;
          }
        }
        if (potionCardSlot < 0) {
          throw new Error("potion trader card (brewing_stand) not found in /shop hub");
        }
        const cardBlob = itemBlob(hubWin.slots[potionCardSlot]);
        if (!cardBlob.includes("解放済み") || !cardBlob.includes("極端ポーション13種")) {
          throw new Error(`unexpected potion hub card lore: ${cardBlob.slice(0, 300)}`);
        }

        const remoteOpen = waitWindowTitle(bot1, "リラ", 15_000);
        remoteOpen.catch(() => {});
        await bot1.clickWindow(potionCardSlot, 0, 0);
        const potionWin = await remoteOpen;
        await ctx.sleep(400);

        const containerEnd = potionWin.inventoryStart ?? potionWin.slots.length - 36;
        const barBase = containerEnd - BAR_SLOTS;
        const extremeSlots = [];
        for (let i = 0; i < barBase; i += 1) {
          const s = potionWin.slots[i];
          if (s && s.name === "potion" && itemBlob(s).includes("買うだけ・買取不可")) {
            extremeSlots.push(i);
          }
        }
        if (extremeSlots.length !== 13) {
          throw new Error(`expected 13 extreme potions in potion GUI, got ${extremeSlots.length}`);
        }

        const beforeBal = balanceMinor();
        const beforeSink = sinkMinor();
        const buyRes = await buyGuiSlot(extremeSlots[0]);
        await untilAccountDelta(`player:${playerUuid()}:fugu_coin`, beforeBal, -buyRes.priceMinor);
        await untilAccountDelta(SINK_ACCOUNT, beforeSink, buyRes.priceMinor);
        await until("extreme potion in inventory", () => countItem(bot1, "potion") >= 1, 10_000);
        await ctx.shot(bot1, "potion-remote-buy");
        await closeIfOpen(bot1);
        return `remote /shop->potion OK; extremeCount=13; bought slot=${extremeSlots[0]} price=${buyRes.priceMinor} (SINK)`;
      },
      120_000
    );

    // 5. /shop search 横断検索確認
    await ctx.step(
      "/shop search 横断検索確認",
      async () => {
        const diamondWin = await openByChat(bot1, "/shop search ダイヤ", "検索: ダイヤ");
        const diamondHits = (diamondWin.slots || [])
          .slice(0, 45)
          .filter((s) => s && s.name && s.name !== "barrier");
        if (diamondHits.length < 1) {
          throw new Error("/shop search ダイヤ returned 0 items");
        }
        const firstBlob = itemBlob(diamondHits[0]);
        if (!firstBlob.includes("取扱:")) {
          throw new Error(`search result missing 取扱: lore: ${firstBlob.slice(0, 240)}`);
        }
        await ctx.shot(bot1, "shop-search-diamond");
        await closeIfOpen(bot1);

        const bagWin = await openByChat(bot1, "/shop search バックパック", "検索: バックパック");
        const bagHits = (bagWin.slots || [])
          .slice(0, 45)
          .filter((s) => s && s.name === "bundle");
        if (bagHits.length !== 5) {
          throw new Error(`/shop search バックパック expected 5 bundles, got ${bagHits.length}`);
        }
        await closeIfOpen(bot1);
        return `search ダイヤ=${diamondHits.length}件; バックパック=${bagHits.length}件`;
      },
      90_000
    );

    // 6. 闇市ザン（blackmarket）下段クリック査定買取＆極端ポーション・訓練かかし売却拒否
    await ctx.step(
      "闇市ザン下段買取＆訓練かかし売却拒否",
      async () => {
        const unlockReply = await rcon(`fuguvillager unlock ${BOT1} blackmarket`);
        ctx.note(`unlock blackmarket -> ${unlockReply}`);
        if (!unlockReply.includes("ザン") || !unlockReply.includes("解放")) {
          throw new Error(`unlock blackmarket unexpected: ${unlockReply}`);
        }

        await rcon(`give ${BOT1} minecraft:diamond 1`);
        await until("diamond in inventory", () => countItem(bot1, "diamond") >= 1, 10_000);

        const swordOracleRows = query(
          "SELECT price FROM price_oracle_catalog WHERE target_id = 'minecraft:diamond_sword'",
          []
        );
        if (!swordOracleRows.length) {
          throw new Error("missing price_oracle_catalog row for minecraft:diamond_sword");
        }
        const swordOracleMinor = Math.max(1, Math.round(Number(swordOracleRows[0].price) * 100));
        const expectedSwordSellMinor = Math.floor((swordOracleMinor * 8000) / 10_000);

        const gachaGive = await rcon(
          `give ${BOT1} minecraft:diamond_sword[custom_data={PublicBukkitValues:{"fugu:gacha_prize":1b,"fugu:enchant_true_sharpness":1500}},enchantments={"minecraft:sharpness":5}] 1`
        );
        if (/Unknown|Error|Expected|Incorrect|不明|構文/i.test(gachaGive)) {
          throw new Error(`give gacha diamond_sword failed: ${gachaGive}`);
        }
        await until("gacha diamond_sword in inventory", () => countItem(bot1, "diamond_sword") === 1, 10_000);
        const gachaPrizeLeaf = await rcon(
          `data get entity ${BOT1} Inventory[{id:"minecraft:diamond_sword"}].components."minecraft:custom_data".PublicBukkitValues."fugu:gacha_prize"`
        );
        if (/Found no elements/i.test(gachaPrizeLeaf) || !/:\s*1b\b/.test(gachaPrizeLeaf)) {
          throw new Error(`gacha_prize PDC missing or unexpected on diamond_sword: ${gachaPrizeLeaf}`);
        }
        const sharpnessLeaf = await rcon(
          `data get entity ${BOT1} Inventory[{id:"minecraft:diamond_sword"}].components."minecraft:custom_data".PublicBukkitValues."fugu:enchant_true_sharpness"`
        );
        if (/Found no elements/i.test(sharpnessLeaf) || !/:\s*1500\b/.test(sharpnessLeaf)) {
          throw new Error(`enchant_true_sharpness PDC missing or unexpected on diamond_sword: ${sharpnessLeaf}`);
        }

        // B-238 fixture: /combat dummy is a paid two-step purchase; fixtures use the
        // RCON admin grant instead (free distribution, fugu.combat.admin console path).
        await rcon("combat admin dummy-backfill-scan");
        // B-238: dummy-backfill-scan walks unloaded chunks asynchronously, so
        // an immediate `combat admin dummy` is fail-closed until the scan
        // completes. Retry the grant for up to 45s (2s arrival wait per try);
        // only an explicit refusal in the sync reply aborts immediately.
        const dummyDeadline = Date.now() + 45_000;
        let dummyGranted = false;
        while (Date.now() < dummyDeadline && !dummyGranted) {
          if (countItem(bot1, "armor_stand") >= 1) {
            dummyGranted = true;
            break;
          }
          const dummyReply = await rcon(`combat admin dummy ${BOT1}`);
          ctx.note(`admin dummy -> ${dummyReply}`);
          // grantAdminDummyIfWithinLimit is async: the sync RCON reply is "" while
          // the ownership count -> main-thread grant is in flight, so only an
          // explicit refusal is an error; await the item arrival itself below.
          if (/できません|失敗|見つかりません|上限|OPのみ/.test(dummyReply)) {
            throw new Error(`admin dummy grant failed: ${dummyReply}`);
          }
          try {
            await until("training dummy in inventory", () => countItem(bot1, "armor_stand") >= 1, 2_000);
            dummyGranted = true;
          } catch {
            // Scan still in flight (fail-closed, no item): retry the grant.
          }
        }
        if (!dummyGranted) {
          throw new Error("training dummy in inventory timed out after 45s of combat admin dummy retries");
        }

        let bmWin = await openByChat(bot1, "/shop sell", "ザン");

        // 6a. diamond 1個を下段クリックで売却 (+300.00 / villagerログ)
        const diamondSlot = findBottomSlot(bmWin, "diamond");
        if (diamondSlot < 0) throw new Error("diamond not found in blackmarket bottom inventory");
        const beforeBal = balanceMinor();
        const beforeTradeId = maxTradeId();
        const sellHeard = ctx.bots.waitMessage(
          bot1,
          (line) => /売却:|買い取れません|売れません/.test(strip(line)),
          20_000
        );
        await bot1.clickWindow(diamondSlot, 0, 0);
        const sellLine = strip(await sellHeard);
        ctx.note(`blackmarket diamond sell -> ${sellLine}`);
        if (!sellLine.includes("売却:") || !sellLine.includes("+300.00")) {
          throw new Error(`expected +300.00 diamond sale, got: ${sellLine}`);
        }
        await untilAccountDelta(`player:${playerUuid()}:fugu_coin`, beforeBal, 30_000);
        const tradeRows = query(
          "SELECT channel, direction, quantity, amount_minor FROM item_trade_log WHERE id > ? AND target_id = 'minecraft:diamond' ORDER BY id DESC LIMIT 1",
          [beforeTradeId]
        );
        if (!tradeRows.length) throw new Error("missing item_trade_log row for diamond sell");
        const row = tradeRows[0];
        if (row.channel !== "villager" || row.direction !== "sell" || Number(row.quantity) !== 1 || Number(row.amount_minor) !== 30_000) {
          throw new Error(`unexpected item_trade_log row: ${JSON.stringify(row)}`);
        }
        await ctx.shot(bot1, "blackmarket-sell");

        // refresh 後も開いているウィンドウ参照を更新
        await ctx.sleep(400);
        bmWin = bot1.currentWindow || bmWin;

        // 6b. ガチャ景品（fugu:gacha_prize）の diamond_sword はエンチャントボーナス 0（Oracle × 80% のみ）
        const swordSlot = findBottomSlot(bmWin, "diamond_sword");
        if (swordSlot < 0) throw new Error("gacha diamond_sword not found in blackmarket bottom inventory");
        const balBeforeSword = balanceMinor();
        const tradeIdBeforeSword = maxTradeId();
        const swordHeard = ctx.bots.waitMessage(
          bot1,
          (line) => /売却:|買い取れません|売れません/.test(strip(line)),
          20_000
        );
        await bot1.clickWindow(swordSlot, 0, 0);
        const swordLine = strip(await swordHeard);
        ctx.note(`blackmarket gacha diamond_sword sell -> ${swordLine} (expectedMinor=${expectedSwordSellMinor})`);
        if (!swordLine.includes("売却:")) {
          throw new Error(`expected gacha diamond_sword sale, got: ${swordLine}`);
        }
        if (swordLine.includes("エンチャント")) {
          throw new Error(`gacha_prize received enchant bonus unexpectedly: ${swordLine}`);
        }
        await untilAccountDelta(`player:${playerUuid()}:fugu_coin`, balBeforeSword, expectedSwordSellMinor);
        const swordTradeRows = query(
          "SELECT channel, direction, quantity, amount_minor FROM item_trade_log WHERE id > ? AND target_id = 'minecraft:diamond_sword' ORDER BY id DESC LIMIT 1",
          [tradeIdBeforeSword]
        );
        if (!swordTradeRows.length) throw new Error("missing item_trade_log row for gacha diamond_sword sell");
        const swordRow = swordTradeRows[0];
        if (swordRow.channel !== "villager" || swordRow.direction !== "sell" || Number(swordRow.quantity) !== 1 || Number(swordRow.amount_minor) !== expectedSwordSellMinor) {
          throw new Error(`unexpected gacha diamond_sword item_trade_log row: ${JSON.stringify(swordRow)}`);
        }
        await ctx.shot(bot1, "blackmarket-gacha-zero-bonus");

        await ctx.sleep(400);
        bmWin = bot1.currentWindow || bmWin;

        // 6c. Step 4 で購入した極端ポーションは闇市でも売却拒否
        const potionSlot = findBottomSlot(bmWin, "potion");
        if (potionSlot < 0) throw new Error("extreme potion not found in blackmarket bottom inventory");
        const balBeforePotion = balanceMinor();
        const potionRefusedPromise = ctx.bots.waitMessage(
          bot1,
          (line) => /買い取れません|売れません|売却:/.test(strip(line)),
          15_000
        );
        await bot1.clickWindow(potionSlot, 0, 0);
        const potionRefused = strip(await potionRefusedPromise);
        if (!potionRefused.includes("買い取れません")) {
          throw new Error(`expected extreme potion sell refusal, got: ${potionRefused}`);
        }
        if (balanceMinor() !== balBeforePotion) {
          throw new Error("balance changed on blocked extreme potion sell");
        }

        // 6d. 無料訓練かかしは闇市でも売却拒否
        const dummySlot = findBottomSlot(bmWin, "armor_stand");
        if (dummySlot < 0) throw new Error("training dummy not found in blackmarket bottom inventory");
        const balBeforeDummy = balanceMinor();
        const dummyRefusedPromise = ctx.bots.waitMessage(
          bot1,
          (line) => /買い取れません|売れません|売却:/.test(strip(line)),
          15_000
        );
        await bot1.clickWindow(dummySlot, 0, 0);
        const dummyRefused = strip(await dummyRefusedPromise);
        if (!dummyRefused.includes("買い取れません")) {
          throw new Error(`expected dummy sell refusal, got: ${dummyRefused}`);
        }
        await ctx.sleep(400);
        if (balanceMinor() !== balBeforeDummy) {
          throw new Error("balance changed on blocked dummy sell");
        }
        if (countItem(bot1, "armor_stand") !== 1) {
          throw new Error("training dummy vanished after blocked sell");
        }
        await ctx.shot(bot1, "blackmarket-dummy-blocked");
        await closeIfOpen(bot1);
        return `diamond +300.00; gacha_prize sword +${(expectedSwordSellMinor / 100).toFixed(2)} (bonus=0); blocked extreme potion & dummy`;
      },
      120_000
    );
  } finally {
    await closeIfOpen(bot1);
    try {
      if (forceload) {
        await rcon(`execute in minecraft:overworld run forceload add ${forceload.x} ${forceload.z}`);
        await ctx.sleep(250);
      }
      if (platform) {
        await rcon(
          `execute in minecraft:overworld positioned ${platform.x1 + 3} ${platform.y + 1} ${platform.z1 + 2} run kill @e[type=minecraft:villager,distance=..16]`
        );
        await rcon(
          `execute in minecraft:overworld run fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:air`
        );
      }
      if (forceload) {
        await rcon(`execute in minecraft:overworld run forceload remove ${forceload.x} ${forceload.z}`);
      }
    } catch (err) {
      ctx.note(`finally entity/block cleanup failed: ${err.message}`);
    }
    for (const name of [BOT1, BOT2]) {
      try {
        await rcon(`deop ${name}`);
        await rcon(`clear ${name}`);
        await rcon(`effect clear ${name}`);
        await rcon(`gamemode survival ${name}`);
      } catch (err) {
        ctx.note(`finally player reset ${name}: ${err.message}`);
      }
    }
    if (releaseOp) {
      await rcon(`deop ${BOT1}`).catch(() => {});
    }
    for (const chat of chats.values()) {
      try {
        chat.stop();
      } catch {
        // already detached
      }
    }
  }
}
