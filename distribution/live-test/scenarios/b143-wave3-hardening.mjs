// B-143 (Wave 3 経済全体堅牢化) 実機ライブ検証シナリオ
// 1. 起動＆全 Wave 3 対象 15 プラグイン稼働確認（fuguViaErr === 0）
// 2. ガチャ購入 100% SINK 統一確認（/gacha pull → system:sink 増・国庫増 0）
// 3. プレイヤー UX 課金 100% SINK 統一＆改名アイテムバイパス拒否（fugu-player-ux）
// 4. 市場（/market、/market fx-resume、Bundled Hold 買付、売却ネット精算、最小手数料 >= 1 minor）
// 5. コマンドハブ /bukka 非同期キャッシュ連続実行確認（fugu-command-hub）
// 6. 看板店バッグ/中身入りコンテナ保護＆購入税 2% ＆ 直接取引（/trade）保護＋連続取引確認

import crypto from "node:crypto";
import { spawnSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";

export const budgetMs = 9 * 60 * 1000;

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const COMMAND_GAP_MS = 11_000;

const SINK_ACCOUNT = "system:sink";
const TREASURY_UUID = "00000000-0000-0000-0000-000000000001";
const ESCROW_UUID = "00000000-0000-0000-0000-000000000002";
const TREASURY_ACCOUNT = `player:${TREASURY_UUID}:fugu_coin`;
const ESCROW_ACCOUNT = `player:${ESCROW_UUID}:fugu_coin`;

const TRADE_PLUS_100_SLOT = 39;
const TRADE_CONFIRM_SLOT = 45;
const GACHA_CLAIM_SLOT = 22;

const EXPECTED_PLUGINS = [
  "FuguCore",
  "FuguTrade",
  "FuguSignShop",
  "FuguAuction",
  "FuguMarket",
  "FuguGacha",
  "FuguBags",
  "FuguHoldings",
  "FuguPlayerUx",
  "FuguEnchantBridge",
  "FuguCrafting",
  "FuguCombat",
  "FuguRpg",
  "FuguCommandHub",
  "FuguVillagerBridge",
];

const SHOP_SPOTS = [
  [33400, 200, 33400],
  [33400, 160, 33400],
  [34400, 200, 34400],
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

function majorFixed(minor) {
  const neg = minor < 0;
  const abs = Math.abs(Math.trunc(minor));
  const body = `${Math.floor(abs / 100)}.${String(abs % 100).padStart(2, "0")}`;
  return `${neg ? "-" : "+"}${body}`;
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
  if (folder !== "26.2" || serverHome.includes("コピー")) {
    throw new Error(`refusing server path ${serverHome}`);
  }
}

function readYamlInt(filePath, key, fallback) {
  try {
    if (!fs.existsSync(filePath)) return fallback;
    const text = fs.readFileSync(filePath, "utf8");
    const escaped = key.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
    const match = text.match(new RegExp(`^${escaped}:\\s*(-?\\d+)`, "m"));
    if (!match) return fallback;
    const num = Number(match[1]);
    return Number.isFinite(num) ? num : fallback;
  } catch {
    return fallback;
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
  const py = path.join(os.tmpdir(), `fugu-b143-sql-${process.pid}.py`);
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

  const gachaPullCostMinor = readYamlInt(
    path.join(serverHome, "plugins", "FuguGacha", "config.yml"),
    "common-pull-cost-minor",
    10_000
  );
  const mirrorCostMinor = readYamlInt(
    path.join(serverHome, "plugins", "FuguPlayerUx", "config.yml"),
    "mirror-cost-minor",
    150_000
  );
  const rtpCostMinor = readYamlInt(
    path.join(serverHome, "plugins", "FuguPlayerUx", "config.yml"),
    "rtp-cost-minor",
    250_000
  );
  const marketCooldownSec = readYamlInt(
    path.join(serverHome, "plugins", "FuguMarket", "config.yml"),
    "trade-cooldown-seconds",
    15
  );

  const lastCmd = new Map();
  const chats = new Map();
  const uuids = {};
  let bot1 = null;
  let bot2 = null;
  let forceload = null;
  let platform = null;
  let chest = null;
  let sign = null;
  let shopReady = false;
  const opHeld = new Set();

  function query(sql, params) {
    return sqlJson(database, sql, params);
  }

  async function rcon(cmd) {
    return strip(await ctx.rcon.command(cmd));
  }

  async function setOp(botName, enable) {
    if (enable) {
      await rcon(`op ${botName}`);
      opHeld.add(botName);
    } else {
      await rcon(`deop ${botName}`);
      opHeld.delete(botName);
    }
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

  function accountMinor(accountId) {
    const rows = query(
      "SELECT balance_minor FROM balance_projections WHERE currency_id = 'fugu_coin' AND account_id = ?",
      [accountId]
    );
    return rows.length ? Number(rows[0].balance_minor) : 0;
  }

  function playerAccount(uuid) {
    return `player:${uuid}:fugu_coin`;
  }

  function chooseUuid(bot) {
    const fromBot = String((bot && bot.uuid) || "").toLowerCase();
    const offline = offlineUuid(bot.username);
    const candidates = [];
    if (/^[0-9a-f-]{36}$/.test(fromBot)) candidates.push(fromBot);
    if (!candidates.includes(offline)) candidates.push(offline);
    const withMoney = candidates.filter((id) => accountMinor(playerAccount(id)) !== 0);
    return withMoney[0] || candidates[0];
  }

  function balanceOf(bot) {
    return accountMinor(playerAccount(uuids[bot.username]));
  }

  function sinkMinor() {
    return accountMinor(SINK_ACCOUNT);
  }

  function treasuryMinor() {
    return accountMinor(TREASURY_ACCOUNT);
  }

  function escrowMinor() {
    return accountMinor(ESCROW_ACCOUNT);
  }

  async function untilAccountDelta(accountId, before, delta, ms = 15_000) {
    const deadline = Date.now() + ms;
    let now = before;
    while (Date.now() < deadline) {
      now = accountMinor(accountId);
      if (now - before === delta) return now;
      await ctx.sleep(250);
    }
    throw new Error(`account ${accountId} delta ${now - before} want ${delta}`);
  }

  async function ensureBalanceMinor(bot, minMinor) {
    const uuid = uuids[bot.username];
    const acct = playerAccount(uuid);
    const current = accountMinor(acct);
    if (current >= minMinor) return current;
    const neededCoins = Math.ceil((minMinor - current) / 100) + 500;
    await setOp(bot.username, true);
    try {
      const ok = await command(
        bot,
        `/fugu asyncreward ${neededCoins}`,
        (t) => t.includes("asyncreward OK") || t.includes("asyncreward 失敗"),
        20_000
      );
      if (!ok.includes("asyncreward OK")) {
        throw new Error(`asyncreward failed for ${bot.username}: ${ok}`);
      }
    } finally {
      await setOp(bot.username, false);
    }
    return await untilAccountDelta(acct, current, neededCoins * 100, 15_000);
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

  async function clearBot(bot) {
    await rcon(`clear ${bot.username}`);
    await until(
      `${bot.username} inventory cleared`,
      () => bot.inventory.items().length === 0,
      10_000
    );
    await ctx.sleep(200);
  }

  async function waitItem(bot, itemName, minCount = 1, timeoutMs = 10_000) {
    return await until(
      `${bot.username} has ${itemName}`,
      () => (countItem(bot, itemName) >= minCount ? true : null),
      timeoutMs
    );
  }

  async function equipItem(bot, itemName) {
    await waitItem(bot, itemName, 1);
    const stack = bot.inventory.items().find((s) => s && s.name === itemName);
    if (!stack) throw new Error(`${bot.username} missing ${itemName}`);
    await bot.equip(stack, "hand");
    await ctx.sleep(300);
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

  async function giveNamedItem(bot, itemId, shortName, displayName) {
    const specs = [
      `${itemId}[minecraft:custom_name={text:"${displayName}"}]`,
      `${itemId}[minecraft:custom_name='"${displayName}"']`,
      `${itemId}[custom_name="${displayName}"]`,
    ];
    let lastErr = "";
    for (const spec of specs) {
      const reply = await rcon(`give ${bot.username} ${spec} 1`);
      if (!/Unknown|Error|Expected|Incorrect|Malformed|不明|構文/i.test(reply)) {
        await waitItem(bot, shortName, 1);
        return reply;
      }
      lastErr = reply;
    }
    throw new Error(`giveNamedItem failed for ${itemId}: ${lastErr}`);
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
    const sequence = ((bot._b143DigSeq || 0) + 1) & 65535;
    bot._b143DigSeq = sequence;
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

  async function claimGachaGui(win) {
    await until(
      "gacha reel reveal (claim slot 22)",
      () => {
        const active = bot1.currentWindow || win;
        const slot = active && active.slots ? active.slots[GACHA_CLAIM_SLOT] : null;
        return slot && slot.name === "lime_concrete" ? active : null;
      },
      12_000
    );
    const active = bot1.currentWindow || win;
    await bot1.clickWindow(GACHA_CLAIM_SLOT, 0, 0);
    await ctx.sleep(400);
    await closeIfOpen(bot1);
  }

  try {
    // 1. 起動＆全 Wave 3 プラグイン正常稼働確認
    await ctx.step(
      "起動＆Wave3全15プラグイン稼働確認",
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

        const logText = readNewLog();
        if (/migration failed|FuguCore failed to start/i.test(logText)) {
          throw new Error("FuguCore failed during startup");
        }
        const scan = ctx.log.scanErrors();
        if (scan.fuguOrViaCount > 0) {
          const sample = scan.lines
            .filter((l) => l.fuguOrVia)
            .slice(0, 3)
            .map((l) => l.text)
            .join(" || ");
          throw new Error(`startup fugu/via errors: ${sample}`);
        }

        bot1 = await ctx.bots.join(BOT1, 90_000);
        bot1.physicsEnabled = false;
        attachChat(bot1);

        bot2 = await ctx.bots.join(BOT2, 90_000);
        bot2.physicsEnabled = false;
        attachChat(bot2);

        for (const name of [BOT1, BOT2]) {
          await setOp(name, false);
          await rcon(`gamemode survival ${name}`);
          await rcon(`effect give ${name} minecraft:slow_falling 1000000 0 true`);
          await rcon(`effect give ${name} minecraft:resistance 1000000 4 true`);
        }
        await clearBot(bot1);
        await clearBot(bot2);

        uuids[BOT1] = chooseUuid(bot1);
        uuids[BOT2] = chooseUuid(bot2);

        await ensureBalanceMinor(bot1, 500_000);
        await ensureBalanceMinor(bot2, 300_000);

        return `15 plugins OK; fuguViaErr=${scan.fuguOrViaCount}; ${BOT1}=${uuids[BOT1]} ${BOT2}=${uuids[BOT2]}`;
      },
      180_000
    );

    // 2. ガチャ購入 100% SINK 統一確認（fugu-gacha）
    await ctx.step(
      "ガチャ100%SINK統一確認",
      async () => {
        await clearBot(bot1);
        // 前回クラッシュ由来の未完了セッションが残っていれば先に回収して冪等化
        const probeMark = chatLines(bot1).length;
        await pause(bot1);
        const pullWinPromise = waitWindowTitle(bot1, "ガチャ", 15_000);
        pullWinPromise.catch(() => {});
        const chatResultPromise = ctx.bots.waitMessage(
          bot1,
          (t) => /ガチャ抽選中|未完了のガチャ|経済が有効|利用できません|空きがありません/.test(strip(t)),
          15_000
        );
        chatResultPromise.catch(() => {});

        const beforeBal = balanceOf(bot1);
        const beforeSink = sinkMinor();
        const beforeTreasury = treasuryMinor();

        bot1.chat("/gacha pull");
        const firstMsg = strip(await chatResultPromise);
        if (firstMsg.includes("未完了のガチャ")) {
          const resumeWin = await openByChat(bot1, "/gacha resume", "ガチャ");
          await claimGachaGui(resumeWin);
          await ctx.sleep(600);
          await clearBot(bot1);
          const retryBal = balanceOf(bot1);
          const retrySink = sinkMinor();
          const retryTreasury = treasuryMinor();
          const retryWin = await openByChat(bot1, "/gacha pull", "ガチャ");
          await claimGachaGui(retryWin);
          await ctx.sleep(700);
          if (bot1.currentWindow && windowTitle(bot1.currentWindow).includes("ガチャ")) {
            await claimGachaGui(bot1.currentWindow);
          }
          await untilAccountDelta(playerAccount(uuids[BOT1]), retryBal, -gachaPullCostMinor);
          await untilAccountDelta(SINK_ACCOUNT, retrySink, gachaPullCostMinor);
          if (treasuryMinor() !== retryTreasury) {
            throw new Error(`treasury changed on gacha pull: ${treasuryMinor() - retryTreasury}`);
          }
          await ctx.shot(bot1, "gacha-sink");
          return `resumed prior session then /gacha pull -${majorFixed(gachaPullCostMinor).slice(1)} -> SINK +${majorFixed(gachaPullCostMinor).slice(1)}, treasury +0`;
        }
        if (!firstMsg.includes("ガチャ抽選中")) {
          throw new Error(`/gacha pull unexpected chat: ${firstMsg}`);
        }

        const win = await pullWinPromise;
        const claimMark = chatLines(bot1).length;
        await claimGachaGui(win);
        await until(
          "gacha prize announced",
          () => chatLines(bot1).slice(claimMark).find((l) => l.includes("チケット コモン")),
          10_000
        );
        // 3% 無料スピン発生時のセッション回収
        await ctx.sleep(700);
        if (bot1.currentWindow && windowTitle(bot1.currentWindow).includes("ガチャ")) {
          ctx.note("free spin triggered on gacha pull; claiming bonus session");
          await claimGachaGui(bot1.currentWindow);
        }

        await untilAccountDelta(playerAccount(uuids[BOT1]), beforeBal, -gachaPullCostMinor);
        await untilAccountDelta(SINK_ACCOUNT, beforeSink, gachaPullCostMinor);
        const treasuryDelta = treasuryMinor() - beforeTreasury;
        if (treasuryDelta !== 0) {
          throw new Error(`treasury changed on /gacha pull: delta=${treasuryDelta}`);
        }

        await ctx.shot(bot1, "gacha-sink");
        return `/gacha pull player ${majorFixed(-gachaPullCostMinor)} sink ${majorFixed(gachaPullCostMinor)} treasury +0.00 (recent=${chatLines(bot1).slice(probeMark).slice(-2).join(" | ")})`;
      },
      90_000
    );

    // 3. プレイヤー UX 課金 100% SINK 統一＆改名アイテムバイパス拒否（fugu-player-ux）
    await ctx.step(
      "UX課金100%SINK＆改名アイテムバイパス拒否",
      async () => {
        // 3a. 金床改名風（PDC なし）の偽ランダムTPの巻物が発動しないこと
        await clearBot(bot1);
        await giveNamedItem(bot1, "minecraft:paper", "paper", "ランダムTPの巻物");
        const pdcRtp = await rcon(
          `data get entity ${BOT1} Inventory[{id:"minecraft:paper"}].components."minecraft:custom_data".PublicBukkitValues."fugu:rtp_scroll"`
        );
        if (!/Found no elements|nothing/i.test(pdcRtp)) {
          throw new Error(`fake paper unexpectedly has fugu:rtp_scroll PDC: ${pdcRtp}`);
        }
        await equipItem(bot1, "paper");
        const balFakePaper = balanceOf(bot1);
        const markPaper = chatLines(bot1).length;
        bot1.activateItem(false);
        await ctx.sleep(1_500);
        const paperChat = chatLines(bot1).slice(markPaper);
        if (paperChat.some((l) => /安全な地点|RTP|テレポート/.test(l))) {
          throw new Error(`fake renamed paper triggered RTP: ${paperChat.join(" | ")}`);
        }
        if (balanceOf(bot1) !== balFakePaper) {
          throw new Error("balance changed on fake renamed RTP paper");
        }

        // 3b. 金床改名風（PDC なし）の偽魔法の鏡が発動しないこと
        await clearBot(bot1);
        await giveNamedItem(bot1, "minecraft:ender_eye", "ender_eye", "魔法の鏡");
        const pdcMirror = await rcon(
          `data get entity ${BOT1} Inventory[{id:"minecraft:ender_eye"}].components."minecraft:custom_data".PublicBukkitValues."fugu:magic_mirror"`
        );
        if (!/Found no elements|nothing/i.test(pdcMirror)) {
          throw new Error(`fake ender_eye unexpectedly has fugu:magic_mirror PDC: ${pdcMirror}`);
        }
        await equipItem(bot1, "ender_eye");
        const balFakeMirror = balanceOf(bot1);
        const markMirror = chatLines(bot1).length;
        bot1.activateItem(false);
        await ctx.sleep(1_500);
        const mirrorChat = chatLines(bot1).slice(markMirror);
        if (mirrorChat.some((l) => /詠唱中|魔法の鏡/.test(l))) {
          throw new Error(`fake renamed ender_eye triggered Mirror: ${mirrorChat.join(" | ")}`);
        }
        if (balanceOf(bot1) !== balFakeMirror) {
          throw new Error("balance changed on fake renamed magic mirror");
        }
        await clearBot(bot1);

        // 3c. 実コマンド課金（/mirror 優先、クールダウン残存時は /rtp → bot2 /mirror へフォールバック）
        const attempts = [
          { bot: bot1, cmd: "/mirror", cost: mirrorCostMinor, okRe: /魔法の鏡で戻りました/, cdRe: /クールダウン中です/ },
          { bot: bot1, cmd: "/rtp", cost: rtpCostMinor, okRe: /^RTP:\s*-?\d+,/, cdRe: /クールダウン中です/ },
          { bot: bot2, cmd: "/mirror", cost: mirrorCostMinor, okRe: /魔法の鏡で戻りました/, cdRe: /クールダウン中です/ },
          { bot: bot2, cmd: "/rtp", cost: rtpCostMinor, okRe: /^RTP:\s*-?\d+,/, cdRe: /クールダウン中です/ },
        ];

        let uxResult = null;
        for (const attempt of attempts) {
          const b = attempt.bot;
          const beforeBal = balanceOf(b);
          const beforeSink = sinkMinor();
          const beforeTreasury = treasuryMinor();
          const reply = await command(
            b,
            attempt.cmd,
            (t) => attempt.okRe.test(t) || attempt.cdRe.test(t) || /残高不足|中止|失敗|戦闘中|オーバーワールド/.test(t),
            25_000
          );
          if (attempt.cdRe.test(reply)) {
            ctx.note(`${b.username} ${attempt.cmd} hit cooldown (${reply}); trying next fallback`);
            continue;
          }
          if (!attempt.okRe.test(reply)) {
            throw new Error(`${b.username} ${attempt.cmd} failed: ${reply}`);
          }
          await untilAccountDelta(playerAccount(uuids[b.username]), beforeBal, -attempt.cost);
          await untilAccountDelta(SINK_ACCOUNT, beforeSink, attempt.cost);
          if (treasuryMinor() !== beforeTreasury) {
            throw new Error(`treasury changed on ${attempt.cmd}: ${treasuryMinor() - beforeTreasury}`);
          }
          await ctx.shot(b, "ux-sink-and-pdc");
          uxResult = `${b.username} ${attempt.cmd} player ${majorFixed(-attempt.cost)} sink ${majorFixed(attempt.cost)} treasury +0.00`;
          break;
        }
        if (!uxResult) {
          throw new Error("all /mirror and /rtp fallbacks were on cooldown");
        }
        return `fake PDC bypass blocked (paper & ender_eye); ${uxResult}`;
      },
      120_000
    );

    // 4. 市場（fugu-market）買付 Bundled Hold・売却ネット精算・/market fx-resume・最小手数料確認
    await ctx.step(
      "市場BundledHold買付＆売却＆fx-resume＆最小手数料",
      async () => {
        // 4a. /market エイリアス GUI 確認
        const marketWin = await openByChat(bot1, "/market", "株と為替");
        const hasMarketItems = (marketWin.slots || []).some((s) => s && s.name && s.name !== "air");
        if (!hasMarketItems) {
          throw new Error("/market GUI opened empty");
        }
        await closeIfOpen(bot1);

        // 4b. OP で /market fx-resume 正常応答確認
        await setOp(BOT1, true);
        let fxResumeReply = "";
        try {
          fxResumeReply = await command(
            bot1,
            "/market fx-resume",
            (t) => /この銘柄は止まっていません|取引停止を消した|権限がありません/.test(t),
            20_000
          );
          if (fxResumeReply.includes("権限がありません")) {
            throw new Error(`/market fx-resume denied even with OP: ${fxResumeReply}`);
          }
        } finally {
          await setOp(BOT1, false);
        }

        // 4c. FUGU 1 コイン買付（Bundled Hold + 最小手数料 >= 0.01 確認）
        let buyLine = "";
        let beforeBuyBal = 0;
        let beforeBuyEscrow = 0;
        for (let attempt = 1; attempt <= 3; attempt += 1) {
          beforeBuyBal = balanceOf(bot1);
          beforeBuyEscrow = escrowMinor();
          buyLine = await command(
            bot1,
            "/market buy FUGU 1",
            (t) => /買った ふぐ水産|取引停止中|値動きの直後|少し待って|できません|上限|足りません|前の注文/.test(t),
            20_000
          );
          if (buyLine.includes("買った ふぐ水産")) break;
          if (buyLine.includes("取引停止中")) {
            await setOp(BOT1, true);
            try {
              await command(bot1, "/market admin resume FUGU", (t) => /取引停止を消した|止まっていません/.test(t));
            } finally {
              await setOp(BOT1, false);
            }
            continue;
          }
          if (/値動きの直後|少し待って|前の注文/.test(buyLine) && attempt < 3) {
            await ctx.sleep(6_000);
            continue;
          }
          throw new Error(`/market buy FUGU 1 failed: ${buyLine}`);
        }
        if (!buyLine.includes("買った ふぐ水産 1.00")) {
          throw new Error(`/market buy FUGU 1 unexpected: ${buyLine}`);
        }
        const buyFeeMatch = buyLine.match(/手数料\s+([0-9]+(?:\.[0-9]+)?)/);
        if (!buyFeeMatch) throw new Error(`buy fee missing in: ${buyLine}`);
        const buyFeeMinor = minorOf(buyFeeMatch[1]);
        if (buyFeeMinor < 1) {
          throw new Error(`minimum fee floor violated on buy 1.00: feeMinor=${buyFeeMinor}`);
        }
        await untilAccountDelta(playerAccount(uuids[BOT1]), beforeBuyBal, -(100 + buyFeeMinor));
        await untilAccountDelta(ESCROW_ACCOUNT, beforeBuyEscrow, 100);
        const buyAt = Date.now();

        // 4d. 取引クールダウン（既定 15 秒）経過後に FUGU 1 コイン売却（ネット精算 + 最小手数料確認）
        const cooldownWaitMs = Math.max(COMMAND_GAP_MS, (marketCooldownSec + 2) * 1000);
        const remainMs = buyAt + cooldownWaitMs - Date.now();
        if (remainMs > 0) await ctx.sleep(remainMs);

        let sellLine = "";
        let beforeSellBal = 0;
        for (let attempt = 1; attempt <= 3; attempt += 1) {
          beforeSellBal = balanceOf(bot1);
          sellLine = await command(
            bot1,
            "/market sell FUGU 1",
            (t) => /売った ふぐ水産|取引停止中|値動きの直後|少し待って|できません|足りません|小さすぎます|前の注文/.test(t),
            20_000
          );
          if (sellLine.includes("売った ふぐ水産")) break;
          if (/値動きの直後|少し待って|前の注文/.test(sellLine) && attempt < 3) {
            await ctx.sleep(6_000);
            continue;
          }
          throw new Error(`/market sell FUGU 1 failed: ${sellLine}`);
        }
        if (!sellLine.includes("売った ふぐ水産 1.00")) {
          throw new Error(`/market sell FUGU 1 unexpected: ${sellLine}`);
        }
        const netMatch = sellLine.match(/受け取り\s+([0-9]+(?:\.[0-9]+)?)/);
        const sellFeeMatch = sellLine.match(/手数料\s+([0-9]+(?:\.[0-9]+)?)/);
        if (!netMatch || !sellFeeMatch) throw new Error(`sell net/fee missing in: ${sellLine}`);
        const sellNetMinor = minorOf(netMatch[1]);
        const sellFeeMinor = minorOf(sellFeeMatch[1]);
        if (sellFeeMinor < 1 || sellNetMinor < 1) {
          throw new Error(`unexpected sell net=${sellNetMinor} fee=${sellFeeMinor} in ${sellLine}`);
        }
        await untilAccountDelta(playerAccount(uuids[BOT1]), beforeSellBal, sellNetMinor);
        await ctx.shot(bot1, "market-buy-sell");
        return `/market GUI OK; fx-resume='${fxResumeReply}'; buy fee=${majorFixed(buyFeeMinor).slice(1)}; sell net=${majorFixed(sellNetMinor).slice(1)} fee=${majorFixed(sellFeeMinor).slice(1)}`;
      },
      120_000
    );

    // 5. コマンドハブ /bukka 非同期キャッシュ稼働確認（fugu-command-hub）
    await ctx.step(
      "/bukka非同期キャッシュ連続実行確認",
      async () => {
        async function runBukka(bot) {
          await pause(bot);
          const mark = chatLines(bot).length;
          const totalHeard = ctx.bots.waitMessage(bot, (l) => strip(l).startsWith("合計"), 20_000);
          bot.chat("/bukka");
          await totalHeard;
          await ctx.sleep(400);
          const got = chatLines(bot).slice(mark);
          const blob = got.join("\n");
          if (blob.includes("物価を出せませんでした")) {
            throw new Error(`/bukka error on ${bot.username}: ${blob}`);
          }
          if (!blob.includes("物価かご") || !blob.includes("合計")) {
            throw new Error(`/bukka incomplete on ${bot.username}: ${blob.slice(0, 400)}`);
          }
          return got.find((l) => l.startsWith("合計")) || "合計 OK";
        }

        const firstTotal = await runBukka(bot1);
        const secondTotal = await runBukka(bot2);
        const scan = ctx.log.scanErrors();
        if (scan.fuguOrViaCount > 0) {
          throw new Error(`errors after /bukka: fuguVia=${scan.fuguOrViaCount}`);
        }
        await ctx.shot(bot1, "bukka-ok");
        return `1st(${BOT1})=${firstTotal}; 2nd(${BOT2})=${secondTotal}`;
      },
      60_000
    );

    // 6. 看板店バッグ/中身入り保護＆2%課税購入 ＋ 直接取引連続取引確認
    await ctx.step(
      "看板店保護＆購入2%＋直接取引保護＆連続取引",
      async () => {
        let spot = null;
        for (const [x, y, z] of SHOP_SPOTS) {
          await rcon(`execute in minecraft:overworld run forceload add ${x} ${z}`);
          forceload = { x, z };
          await ctx.sleep(400);
          const below = await rcon(`execute in minecraft:overworld if block ${x} ${y - 1} ${z} minecraft:air`);
          const feet = await rcon(`execute in minecraft:overworld if block ${x} ${y} ${z} minecraft:air`);
          const east = await rcon(`execute in minecraft:overworld if block ${x + 2} ${y} ${z} minecraft:air`);
          if (passed(below) && passed(feet) && passed(east)) {
            spot = { x, y, z };
            break;
          }
          await rcon(`execute in minecraft:overworld run forceload remove ${x} ${z}`);
          forceload = null;
        }
        if (!spot) throw new Error("no clear spot for sign shop");

        platform = { x1: spot.x - 3, y: spot.y - 1, z1: spot.z - 3, x2: spot.x + 3, z2: spot.z + 3 };
        await rcon(
          `execute in minecraft:overworld run fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:stone`
        );
        chest = { x: spot.x, y: spot.y, z: spot.z };
        const placedChest = await rcon(
          `execute in minecraft:overworld run setblock ${chest.x} ${chest.y} ${chest.z} minecraft:chest`
        );
        if (!/Changed the block/i.test(placedChest)) {
          throw new Error(`chest setblock failed: ${placedChest}`);
        }
        await ctx.sleep(200);
        await rcon(`item replace block ${chest.x} ${chest.y} ${chest.z} container.0 with minecraft:emerald 1`);

        // bot2 をチェストの東+2へ配置して視線を固定
        await rcon(`execute in minecraft:overworld run tp ${BOT2} ${chest.x + 2.5} ${chest.y} ${chest.z + 0.5}`);
        await waitPos(bot2, chest.x + 2.5, chest.y, chest.z + 0.5);
        await bot2.lookAt(vec(bot2, chest.x + 0.5, chest.y + 0.5, chest.z + 0.5), true);
        await ctx.sleep(300);

        // 6a. fugu:bag_instance PDC 付きバッグを店舗商品にしようとして拒否されること
        await clearBot(bot2);
        const bagGive = await rcon(`bag give ${BOT2} common`);
        if (!bagGive.includes("渡しました")) {
          throw new Error(`bag give failed: ${bagGive}`);
        }
        await equipItem(bot2, "bundle");
        const bagReject = await command(
          bot2,
          "/fugushop create 100 販売",
          (t) => /バッグは看板店で扱えません|店を作成しました|見てください/.test(t)
        );
        if (!bagReject.includes("バッグは看板店で扱えません")) {
          throw new Error(`expected bag rejection in SignShop, got: ${bagReject}`);
        }

        // 6b. 中身入りバンドルを店舗商品にしようとして拒否されること
        await clearBot(bot2);
        const filledBundleGive = await rcon(
          `give ${BOT2} minecraft:bundle[minecraft:bundle_contents=[{id:"minecraft:dirt",count:1}]] 1`
        );
        if (/Unknown|Error|Expected|Incorrect|不明|構文/i.test(filledBundleGive)) {
          throw new Error(`give filled bundle failed: ${filledBundleGive}`);
        }
        await equipItem(bot2, "bundle");
        const bundleReject = await command(
          bot2,
          "/fugushop create 100 販売",
          (t) => /中身のあるコンテナ|店を作成しました|見てください/.test(t)
        );
        if (!bundleReject.includes("中身のあるコンテナ")) {
          throw new Error(`expected filled bundle rejection in SignShop, got: ${bundleReject}`);
        }

        // 6c. 正常な看板店作成（emerald @ 100）＆ bot1 購入（税 2%: 2.00 → 国庫+1 / SINK+1）
        await clearBot(bot2);
        await rcon(`item replace entity ${BOT2} weapon.mainhand with minecraft:emerald 1`);
        await waitItem(bot2, "emerald", 1);
        await bot2.lookAt(vec(bot2, chest.x + 0.5, chest.y + 0.5, chest.z + 0.5), true);
        await ctx.sleep(300);
        const created = await command(
          bot2,
          "/fugushop create 100 販売",
          (t) => /店を作成しました|見てください|手に持って|既に店/.test(t)
        );
        if (!created.includes("店を作成しました")) {
          throw new Error(`shop create failed: ${created}`);
        }
        shopReady = true;
        sign = await findSign(chest);
        if (!sign) throw new Error("oak_wall_sign not found next to chest");

        await clearBot(bot1);
        await rcon(`execute in minecraft:overworld run tp ${BOT1} ${chest.x - 2.5} ${chest.y} ${chest.z + 0.5}`);
        await waitPos(bot1, chest.x - 2.5, chest.y, chest.z + 0.5);
        const chestBlock = await until(
          "shop chest chunk for bot1",
          () => {
            const found = bot1.blockAt(vec(bot1, chest.x, chest.y, chest.z));
            return found && found.name.includes("chest") ? found : null;
          },
          10_000
        );

        const beforeShopBot1 = balanceOf(bot1);
        const beforeShopBot2 = balanceOf(bot2);
        const beforeShopTreasury = treasuryMinor();
        const beforeShopSink = sinkMinor();
        const markBuyer = chatLines(bot1).length;
        const markOwner = chatLines(bot2).length;

        await leftClick(bot1, chestBlock, "packet");
        let bought = null;
        try {
          bought = await until(
            "signshop buy chat",
            () => chatLines(bot1).slice(markBuyer).find((l) => l.includes("購入:")),
            15_000
          );
        } catch {
          await leftClick(bot1, chestBlock, "dig");
          bought = await until(
            "signshop buy chat retry",
            () => chatLines(bot1).slice(markBuyer).find((l) => l.includes("購入:")),
            15_000
          );
        }
        const sold = await until(
          "signshop owner sale chat",
          () => chatLines(bot2).slice(markOwner).find((l) => l.includes("売上:")),
          10_000
        );
        if (!bought.includes("100.00") || bought.includes("税")) {
          throw new Error(`unexpected signshop buyer line: ${bought}`);
        }
        if (!sold.includes("（税 2%: 2.00）") || !sold.includes("98.00")) {
          throw new Error(`unexpected signshop owner line: ${sold}`);
        }
        await untilAccountDelta(playerAccount(uuids[BOT1]), beforeShopBot1, -10_000);
        await untilAccountDelta(playerAccount(uuids[BOT2]), beforeShopBot2, 9_800);
        await untilAccountDelta(TREASURY_ACCOUNT, beforeShopTreasury, 100);
        await untilAccountDelta(SINK_ACCOUNT, beforeShopSink, 100);
        await waitItem(bot1, "emerald", 1);
        await ctx.shot(bot1, "signshop-hardened");

        // 看板店を削除
        await bot2.lookAt(vec(bot2, chest.x + 0.5, chest.y + 0.5, chest.z + 0.5), true);
        await ctx.sleep(300);
        const removed = await command(
          bot2,
          "/fugushop remove",
          (t) => /店を削除しました|見つかりません/.test(t)
        );
        if (!removed.includes("店を削除しました")) {
          throw new Error(`shop remove failed: ${removed}`);
        }
        shopReady = false;

        // 6d. /trade 連続取引＆中身入りバンドル拒否確認
        async function runTradeWithBundleCheck(checkBundleReject) {
          await clearBot(bot1);
          if (checkBundleReject) {
            await rcon(
              `give ${BOT1} minecraft:bundle[minecraft:bundle_contents=[{id:"minecraft:dirt",count:1}]] 1`
            );
            await waitItem(bot1, "bundle", 1);
          }

          await pause(bot1);
          const open1 = waitWindowTitle(bot1, "取引", 15_000);
          const open2 = waitWindowTitle(bot2, "取引", 15_000);
          const started = ctx.bots.waitMessage(
            bot1,
            (t) => /取引を開始|すでに別の取引|相手は別の取引/.test(strip(t)),
            15_000
          );
          open1.catch(() => {});
          open2.catch(() => {});
          started.catch(() => {});
          bot1.chat(`/trade ${BOT2}`);

          const startLine = strip(await started);
          if (!startLine.includes("取引を開始")) {
            throw new Error(`/trade ${BOT2} failed: ${startLine}`);
          }
          const win1 = await open1;
          await open2;
          await ctx.sleep(500);

          if (checkBundleReject) {
            const bundleSlot = findBottomSlot(win1, "bundle");
            if (bundleSlot < 0) throw new Error("filled bundle missing from trade bottom inv");
            const markReject = chatLines(bot1).length;
            await bot1.clickWindow(bundleSlot, 0, 1);
            const rejectLine = await until(
              "trade filled bundle rejection",
              () => chatLines(bot1).slice(markReject).find((l) => l.includes("中身のあるシュルカー/バンドルは取引できません")),
              10_000
            );
            ctx.note(`trade reject -> ${rejectLine}`);
          }

          const beforeT1 = balanceOf(bot1);
          const beforeT2 = balanceOf(bot2);
          const beforeTTreasury = treasuryMinor();
          const beforeTSink = sinkMinor();

          const offerMark = chatLines(bot1).length;
          await bot1.clickWindow(TRADE_PLUS_100_SLOT, 0, 0);
          await until(
            "trade +100 offered",
            () => chatLines(bot1).slice(offerMark).find((l) => l.includes("出すコイン:") && l.includes("100.00")),
            10_000
          );

          const confirmMark = chatLines(bot1).length;
          await bot1.clickWindow(TRADE_CONFIRM_SLOT, 0, 0);
          await ctx.sleep(350);
          await bot2.clickWindow(TRADE_CONFIRM_SLOT, 0, 0);
          await until(
            "trade both confirmed",
            () => chatLines(bot1).slice(confirmMark).some((l) => l.includes("双方確認")),
            10_000
          );

          await ctx.sleep(3_400);
          const finalMark = chatLines(bot1).length;
          await bot1.clickWindow(TRADE_CONFIRM_SLOT, 0, 0);
          await ctx.sleep(350);
          await bot2.clickWindow(TRADE_CONFIRM_SLOT, 0, 0);

          const early = chatLines(bot1).slice(finalMark).find((l) => l.includes("最終確認まで"));
          if (early) {
            await ctx.sleep(1_200);
            await bot1.clickWindow(TRADE_CONFIRM_SLOT, 0, 0);
            await ctx.sleep(350);
            await bot2.clickWindow(TRADE_CONFIRM_SLOT, 0, 0);
          }

          const settled = await until(
            "trade settled",
            () => chatLines(bot1).slice(finalMark).find((l) => l.includes("取引成立") || l.includes("取引失敗")),
            20_000
          );
          if (!settled.includes("取引成立")) {
            throw new Error(`trade did not settle: ${settled}`);
          }
          await untilAccountDelta(playerAccount(uuids[BOT1]), beforeT1, -10_000);
          await untilAccountDelta(playerAccount(uuids[BOT2]), beforeT2, 9_800);
          await untilAccountDelta(TREASURY_ACCOUNT, beforeTTreasury, 100);
          await untilAccountDelta(SINK_ACCOUNT, beforeTSink, 100);
          await ctx.sleep(400);
        }

        await runTradeWithBundleCheck(true);
        await runTradeWithBundleCheck(false);

        return `SignShop bag/bundle rejected + buy -100/+98/tax+2; 2 consecutive /trade + bundle reject OK`;
      },
      180_000
    );
  } finally {
    await closeIfOpen(bot1);
    await closeIfOpen(bot2);
    if (bot1) {
      try {
        await pause(bot1);
        bot1.chat("/trade cancel");
        await ctx.sleep(300);
      } catch {
        // ignore
      }
    }
    try {
      if (forceload) {
        await rcon(`execute in minecraft:overworld run forceload add ${forceload.x} ${forceload.z}`);
        await ctx.sleep(250);
      }
      if (shopReady && bot2 && chest) {
        try {
          await rcon(`execute in minecraft:overworld run tp ${BOT2} ${chest.x + 2.5} ${chest.y} ${chest.z + 0.5}`);
          await ctx.sleep(300);
          await bot2.lookAt(vec(bot2, chest.x + 0.5, chest.y + 0.5, chest.z + 0.5), true);
          await ctx.sleep(300);
          await pause(bot2);
          bot2.chat("/fugushop remove");
          await ctx.sleep(500);
        } catch {
          // ignore
        }
      }
      if (sign) {
        await rcon(`execute in minecraft:overworld run setblock ${sign.x} ${sign.y} ${sign.z} minecraft:air`);
      }
      if (chest) {
        await rcon(`execute in minecraft:overworld run setblock ${chest.x} ${chest.y} ${chest.z} minecraft:air`);
      }
      if (platform) {
        await rcon(
          `execute in minecraft:overworld run fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:air`
        );
      }
      if (forceload) {
        await rcon(`execute in minecraft:overworld run forceload remove ${forceload.x} ${forceload.z}`);
      }
    } catch (err) {
      ctx.note(`finally block cleanup failed: ${err.message}`);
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
    for (const name of [...opHeld]) {
      await rcon(`deop ${name}`).catch(() => {});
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
