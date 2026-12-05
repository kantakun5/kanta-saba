// B-081. Parent runs this on the verify server. Do not run the file by itself.
//
// 1. /fuguprice reset-to-table --all, then stored netherite_scrap base is 2500.
// 2. /shop sell of 1 netherite scrap pays 2000.00 (80% of 2500).
// 3. A barrier has no table price and is refused. The balance does not move.
// 4. A trident with Impaling I pays the oracle sell plus round(45 * sqrt(1)) = 45.
// 5. A miner minion linked to a chest sells 1 coal, and item_trade_log records channel minion.
//
// Player chat stays 11 seconds apart. Core sqlite is opened read-only.

import crypto from "node:crypto";
import { spawnSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";

export const budgetMs = 10 * 60 * 1000;

const BOT = "fugubot1";
const COMMAND_GAP_MS = 11_000;
const NO_PRICE = "このアイテムは値段が決まっていないので売れません";
const SPOT = { x: 31000, y: 200, z: 31000 };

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
  const py = path.join(os.tmpdir(), `fugu-price-sql-${process.pid}.py`);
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

function findSlot(window, name, from) {
  const slots = window.slots || [];
  for (let i = from; i < slots.length; i += 1) {
    const slot = slots[i];
    if (slot && slot.name === name) return i;
  }
  return -1;
}

function slotNames(window, from, to) {
  const slots = window.slots || [];
  const names = [];
  const end = Math.min(to, slots.length);
  for (let i = from; i < end; i += 1) {
    if (slots[i]) names.push(`${i}:${slots[i].name}`);
  }
  return names.join(",") || "(empty)";
}

function waitWindow(bot, ms = 12_000) {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      bot.removeListener("windowOpen", onOpen);
      reject(new Error("window timeout"));
    }, ms);
    function onOpen(window) {
      clearTimeout(timer);
      resolve(window);
    }
    bot.once("windowOpen", onOpen);
  });
}

export async function run(ctx) {
  const serverHome = process.env.FUGU_SERVER;
  assertVerify(serverHome);
  const database = path.join(serverHome, "plugins", "FuguCore", "fugu-core.db");
  const lastCmd = new Map();
  let bot = null;
  let seq = 1;
  let linked = false;
  const chest = { x: SPOT.x + 4, y: SPOT.y + 1, z: SPOT.z };
  const floor = { x: SPOT.x + 2, y: SPOT.y, z: SPOT.z };
  const minionAt = { x: floor.x, y: floor.y + 1, z: floor.z };

  function query(sql, params) {
    return sqlJson(database, sql, params);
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

  function accountId(uuid) {
    return `player:${uuid}:fugu_coin`;
  }

  function balanceOf(uuid) {
    const rows = query(
      "SELECT balance_minor FROM balance_projections WHERE account_id = ?",
      [accountId(uuid)]
    );
    if (!rows.length) return 0;
    return Number(rows[0].balance_minor);
  }

  let cachedUuid = "";
  function chooseUuid() {
    if (cachedUuid) return cachedUuid;
    const fromBot = String(bot.uuid || "").toLowerCase();
    const offline = offlineUuid(BOT);
    const candidates = [];
    if (/^[0-9a-f-]{36}$/.test(fromBot)) candidates.push(fromBot);
    if (!candidates.includes(offline)) candidates.push(offline);
    const withMoney = candidates.filter((id) => balanceOf(id) !== 0);
    cachedUuid = withMoney[0] || candidates[0];
    if (fromBot && fromBot !== offline) ctx.note(`uuid bot=${fromBot} offline=${offline} using=${cachedUuid}`);
    return cachedUuid;
  }

  function maxTradeId() {
    const rows = query("SELECT COALESCE(MAX(id), 0) AS id FROM item_trade_log", []);
    return Number(rows[0].id);
  }

  async function untilBalance(uuid, before, delta, ms = 12_000) {
    const deadline = Date.now() + ms;
    let now = before;
    while (Date.now() < deadline) {
      now = balanceOf(uuid);
      if (now - before === delta) return now;
      await ctx.sleep(250);
    }
    throw new Error(`balance delta ${now - before} want ${delta}`);
  }

  async function openShop() {
    await pause();
    const pending = waitWindow(bot);
    bot.chat("/shop sell");
    return pending;
  }

  async function click(slot) {
    try {
      await bot.clickWindow(slot, 0, 0);
    } catch (err) {
      ctx.note(`click ${slot}: ${err.message}`);
    }
  }

  function closeWindow() {
    const window = bot && bot.currentWindow;
    if (!window) return;
    try {
      bot.closeWindow(window);
    } catch {
      // already closed
    }
  }

  async function clearHotbar() {
    await rcon(`clear ${BOT}`);
    const deadline = Date.now() + 8_000;
    while (Date.now() < deadline) {
      if (bot.inventory.items().length === 0) return;
      await ctx.sleep(200);
    }
    throw new Error(`inventory not empty: ${bot.inventory.items().map((item) => item.name).join(",")}`);
  }

  async function waitItem(name) {
    const deadline = Date.now() + 8_000;
    while (Date.now() < deadline) {
      if (countItem(bot, name) >= 1) return;
      await ctx.sleep(200);
    }
    throw new Error(`missing ${name}: ${bot.inventory.items().map((item) => item.name).join(",") || "(empty)"}`);
  }

  async function openMinion() {
    const Vec = bot.entity.position.constructor;
    const deadline = Date.now() + 5_000;
    while (Date.now() < deadline) {
      const block = bot.blockAt(new Vec(minionAt.x, minionAt.y, minionAt.z));
      if (block && block.name === "player_head") {
        const pending = waitWindow(bot, 8_000);
        await useBlock(minionAt);
        return pending;
      }
      const stand = Object.values(bot.entities).find((entity) => {
        if (!entity || entity === bot.entity || !entity.position) return false;
        const dx = Math.abs(entity.position.x - (minionAt.x + 0.5));
        const dz = Math.abs(entity.position.z - (minionAt.z + 0.5));
        const dy = Math.abs(entity.position.y - minionAt.y);
        return dx < 1.6 && dz < 1.6 && dy < 2.5 && entity.name && entity.name !== "item";
      });
      if (stand) {
        const pending = waitWindow(bot, 8_000);
        try {
          await bot.lookAt(stand.position.offset(0, 0.5, 0), true);
        } catch (err) {
          ctx.note(`look minion: ${err.message}`);
        }
        bot._client.write("use_entity", {
          target: stand.id,
          hand: "main_hand",
          location: { x: 0, y: 0.5, z: 0 },
          sneaking: false,
        });
        return pending;
      }
      await ctx.sleep(200);
    }
    const names = Object.values(bot.entities)
      .filter((entity) => entity && entity !== bot.entity && entity.name)
      .map((entity) => entity.name)
      .slice(0, 8)
      .join(",");
    const block = bot.blockAt(new Vec(minionAt.x, minionAt.y, minionAt.z));
    throw new Error(`minion not found; block=${block ? block.name : "none"} entities=${names || "none"}`);
  }

  async function useBlock(pos) {
    const Vec = bot.entity.position.constructor;
    const block = bot.blockAt(new Vec(pos.x, pos.y, pos.z));
    if (!block) throw new Error(`unloaded block ${pos.x} ${pos.y} ${pos.z}`);
    try {
      await bot.lookAt(block.position.offset(0.5, 0.5, 0.5), true);
    } catch (err) {
      ctx.note(`look: ${err.message}`);
    }
    seq += 1;
    bot._client.write("block_place", {
      hand: "main_hand",
      location: block.position,
      direction: 1,
      cursorX: 0.5,
      cursorY: 0.5,
      cursorZ: 0.5,
      insideBlock: false,
      worldBorderHit: false,
      sequence: seq,
    });
    return block;
  }

  async function clearPad() {
    await rcon(
      `execute positioned ${SPOT.x + 2} ${SPOT.y + 1} ${SPOT.z} run kill @e[type=!player,distance=..8]`
    ).catch(() => {});
  }

  async function cleanup() {
    if (bot) {
      try {
        await pause();
        bot.chat("/minionsell off");
      } catch (err) {
        ctx.note(`minionsell off: ${err.message}`);
      }
    }
    await clearPad();
    await rcon(
      `fill ${SPOT.x - 2} ${SPOT.y} ${SPOT.z - 2} ${SPOT.x + 6} ${SPOT.y + 3} ${SPOT.z + 2} minecraft:air`
    ).catch(() => {});
    await rcon(`forceload remove ${SPOT.x} ${SPOT.z}`).catch(() => {});
  }

  try {
    await ctx.step(
      "reset table",
      async () => {
        const reply = await rcon("fuguprice reset-to-table --all");
        ctx.note(reply.slice(0, 240));
        if (!reply.includes("値段表へ戻しました") || !reply.includes("まで止まります")) {
          throw new Error(reply.slice(0, 300));
        }
        const rows = query(
          "SELECT target_id, price FROM price_oracle_catalog WHERE target_id IN ('minecraft:netherite_scrap', 'minecraft:trident', 'minecraft:coal')",
          []
        );
        const prices = new Map(rows.map((row) => [row.target_id, Number(row.price)]));
        if (prices.get("minecraft:netherite_scrap") !== 2500) {
          throw new Error(`netherite_scrap stored ${prices.get("minecraft:netherite_scrap")}`);
        }
        if (prices.get("minecraft:trident") !== 1875) {
          throw new Error(`trident stored ${prices.get("minecraft:trident")}`);
        }
        if (prices.get("minecraft:coal") !== 2) {
          throw new Error(`coal stored ${prices.get("minecraft:coal")}`);
        }
        const pauseRows = query("SELECT jev_paused_until_epoch_sec AS until FROM price_oracle_control WHERE id = 1", []);
        const until = pauseRows.length ? Number(pauseRows[0].until) : 0;
        if (!(until > Date.now() / 1000)) throw new Error(`jev pause until ${until}`);
        return `netherite_scrap=2500 pausedUntil=${until}`;
      },
      30_000
    );

    await ctx.step(
      "join",
      async () => {
        bot = await ctx.bots.join(BOT, 90_000);
        bot.physicsEnabled = false;
        await ctx.sleep(800);
        await rcon(`op ${BOT}`);
        await rcon(`fuguvillager unlock ${BOT} blackmarket`);
        await rcon(`gamemode survival ${BOT}`);
        await rcon(`effect give ${BOT} minecraft:resistance 1000000 4 true`);
        return String(bot.uuid);
      },
      120_000
    );

    const uuid = () => chooseUuid();

    async function sellPriced(name, give, plusText, deltaMinor, tradeId, extraText) {
      await clearHotbar();
      const given = await rcon(give);
      ctx.note(given.slice(0, 180));
      await waitItem(name);
      const before = balanceOf(uuid());
      const beforeId = maxTradeId();
      const window = await openShop();
      await ctx.sleep(600);
      const start = Number.isFinite(window.inventoryStart) ? window.inventoryStart : Math.max(0, (window.slots || []).length - 36);
      const slot = findSlot(window, name, start);
      if (slot < 0) throw new Error(`${name} not in sell window [${slotNames(window, start, start + 36)}]`);
      const heard = ctx.bots.waitMessage(bot, (line) => /売却|値段が決まっていない|買い取れ/.test(strip(line)), 20_000);
      await click(slot);
      const line = strip(await heard);
      closeWindow();
      if (!line.includes(plusText)) throw new Error(`sell text: ${line}`);
      if (extraText && !line.includes(extraText)) throw new Error(`sell text missing ${extraText}: ${line}`);
      await untilBalance(uuid(), before, deltaMinor);
      const rows = query(
        "SELECT channel, direction, quantity, amount_minor FROM item_trade_log WHERE id > ? AND target_id = ? ORDER BY id DESC LIMIT 1",
        [beforeId, tradeId]
      );
      if (!rows.length) throw new Error(`no trade log for ${tradeId}`);
      const row = rows[0];
      if (row.channel !== "villager" || row.direction !== "sell" || Number(row.quantity) !== 1) {
        throw new Error(`trade log ${JSON.stringify(row)}`);
      }
      if (Number(row.amount_minor) !== deltaMinor) {
        throw new Error(`trade amount ${row.amount_minor} want ${deltaMinor}`);
      }
      return line.slice(0, 220);
    }

    await ctx.step(
      "sell netherite scrap",
      async () => sellPriced("netherite_scrap", `give ${BOT} minecraft:netherite_scrap 1`, "+2000.00", 200_000, "minecraft:netherite_scrap"),
      60_000
    );

    await ctx.step(
      "refuse unpriced barrier",
      async () => {
        await clearHotbar();
        await rcon(`give ${BOT} minecraft:barrier 1`);
        await waitItem("barrier");
        const before = balanceOf(uuid());
        const beforeId = maxTradeId();
        const window = await openShop();
        await ctx.sleep(600);
        const start = Number.isFinite(window.inventoryStart) ? window.inventoryStart : Math.max(0, (window.slots || []).length - 36);
        const slot = findSlot(window, "barrier", start);
        if (slot < 0) throw new Error(`barrier not in sell window [${slotNames(window, start, start + 36)}]`);
        const heard = ctx.bots.waitMessage(bot, (line) => strip(line).includes("値段が決まっていない") || strip(line).includes("売却:"), 20_000);
        await click(slot);
        const line = strip(await heard);
        closeWindow();
        if (!line.includes(NO_PRICE)) throw new Error(line);
        await ctx.sleep(800);
        const after = balanceOf(uuid());
        if (after !== before) throw new Error(`balance moved ${after - before}`);
        if (countItem(bot, "barrier") < 1) throw new Error("barrier was consumed");
        const rows = query("SELECT id FROM item_trade_log WHERE id > ? AND target_id = 'minecraft:barrier'", [beforeId]);
        if (rows.length) throw new Error("unpriced barrier was logged");
        return line;
      },
      60_000
    );

    await ctx.step(
      "sell enchanted trident",
      async () =>
        sellPriced(
          "trident",
          `fuguenchant give trident impaling 1 ${BOT}`,
          "+1545.00",
          154_500,
          "minecraft:trident",
          "エンチャント +45.00"
        ),
      60_000
    );

    await ctx.step(
      "minion sale logged",
      async () => {
        await clearHotbar();
        await rcon(`tp ${BOT} ${SPOT.x + 0.5} ${SPOT.y + 1} ${SPOT.z + 0.5}`);
        await rcon(`forceload add ${SPOT.x} ${SPOT.z}`);
        await clearPad();
        await rcon(
          `fill ${SPOT.x - 2} ${SPOT.y} ${SPOT.z - 2} ${SPOT.x + 6} ${SPOT.y} ${SPOT.z + 2} minecraft:stone`
        );
        await rcon(`setblock ${chest.x} ${chest.y} ${chest.z} minecraft:chest`);
        await ctx.sleep(500);
        // Make repeated runs idempotent: old minions/links must not leak in.
        await rcon(`axminions reset ${BOT}`);
        await ctx.sleep(300);
        const gave = await rcon(`axminions give ${BOT} miner 1`);
        ctx.note(gave.slice(0, 180));
        if (/disabled|拒否|unknown|不明/i.test(gave)) throw new Error(gave);
        await waitItem("player_head");
        const head = bot.inventory.items().find((item) => item && item.name === "player_head");
        await bot.equip(head, "hand");
        const Vec = bot.entity.position.constructor;
        const floorBlock = bot.blockAt(new Vec(floor.x, floor.y, floor.z));
        if (!floorBlock || floorBlock.name !== "stone") throw new Error(`floor is ${floorBlock && floorBlock.name}`);
        try {
          await bot.lookAt(floorBlock.position.offset(0.5, 1, 0.5), true);
        } catch (err) {
          ctx.note(`look floor: ${err.message}`);
        }
        seq += 1;
        bot._client.write("block_place", {
          hand: "main_hand",
          location: floorBlock.position,
          direction: 1,
          cursorX: 0.5,
          cursorY: 1,
          cursorZ: 0.5,
          insideBlock: false,
          worldBorderHit: false,
          sequence: seq,
        });
        await ctx.sleep(400);
        const gui = await openMinion();
        ctx.note(`minion gui ${slotNames(gui, 0, 27)}`);
        const linkSlot = 11;
        const linkHeard = ctx.bots.waitMessage(
          bot,
          (line) => {
            const text = strip(line);
            return text.includes("接続を開始しました") || text.includes("接続") || text.includes("解除");
          },
          12_000
        );
        await click(linkSlot);
        let started = strip(await linkHeard);
        if (started.includes("解除しました")) {
          const again = ctx.bots.waitMessage(
            bot,
            (line) => {
              const text = strip(line);
              return text.includes("接続を開始しました") || text.includes("接続") || text.includes("解除");
            },
            12_000
          );
          await click(linkSlot);
          started = strip(await again);
        }
        if (!started.includes("接続を開始しました")) throw new Error(started);
        closeWindow();
        await ctx.sleep(400);
        const linkedHeard = ctx.bots.waitMessage(
          bot,
          (line) => strip(line).includes("接続しました") || strip(line).includes("接続できません"),
          12_000
        );
        await useBlock(chest);
        const linkedLine = strip(await linkedHeard);
        if (!linkedLine.includes("ミニオンをチェストに接続しました")) throw new Error(linkedLine);
        linked = true;
        const replaced = await rcon(`item replace block ${chest.x} ${chest.y} ${chest.z} container.0 with minecraft:coal 1`);
        ctx.note(replaced.slice(0, 160));
        await pause();
        const statusHeard = ctx.bots.waitMessage(bot, (line) => strip(line).includes("自動売却"), 15_000);
        bot.chat("/minionsell on");
        const status = strip(await statusHeard);
        if (!status.includes("オンにしました") && !status.includes("オン")) throw new Error(status);
        await pause();
        const shown = ctx.bots.waitMessage(bot, (line) => strip(line).includes("自動売却"), 15_000);
        bot.chat("/minionsell status");
        const statusLine = strip(await shown);
        if (!statusLine.includes("上限なし")) throw new Error(statusLine);
        const minionBefore = balanceOf(uuid());
        const beforeId = maxTradeId();
        const runReply = await rcon("minionsell run");
        ctx.note(runReply.slice(0, 200));
        const deadline = Date.now() + 20_000;
        let row = null;
        while (Date.now() < deadline) {
          const rows = query(
            "SELECT channel, direction, target_id, quantity, amount_minor FROM item_trade_log WHERE id > ? AND channel = 'minion' ORDER BY id DESC LIMIT 1",
            [beforeId]
          );
          if (rows.length) {
            row = rows[0];
            break;
          }
          await ctx.sleep(400);
        }
        if (!row) throw new Error(`minion sale not logged; run=${runReply.slice(0, 180)}`);
        if (row.target_id !== "minecraft:coal" || row.direction !== "sell" || Number(row.quantity) !== 1) {
          throw new Error(`minion row ${JSON.stringify(row)}`);
        }
        if (Number(row.amount_minor) !== 160) throw new Error(`minion amount ${row.amount_minor} want 160`);
        // The real payout must land in the owner's balance, not only in item_trade_log.
        await untilBalance(uuid(), minionBefore, 160);
        return `minion coal 1.60; balance +160; ${statusLine}`;
      },
      150_000
    );
  } finally {
    await cleanup();
  }
}
