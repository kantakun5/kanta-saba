// B-149 Fugu Raid Reborn 2-Bot ライブ検証シナリオ
// 1. 準備: fugubot1 / fugubot2 接続、残高確保、CD リセット、非 OP の /raid rebuild・/raid resetcd 拒否確認
// 2. ロビー＆パーティ: /menu ホームから raid_start「レイド開始」を探索確認（現行期待 slot 32・クリックなし） -> /raid ロビー開放 -> PT 作成/招待/参加/Ready -> /raid start tier1 12345 (各自 1,000 コイン SINK 課金)
// 3. 空間・保護・リフト: 2F レイアウト (BOSS_ARENA あり) 確認、/bag・/shop 遮断、ジャンプ/しゃがみ無効、1F リフト右クリック 2 秒チャージで 2F 移動
// 4. ボス戦＆1% 個別封印書: 両ボットでボスへ >=1% ダメージ＆討伐 -> 両名とも秘伝スキル封印書獲得、レイド内開封拒否確認
// 5. 抽出防衛＆帰還後換金・開封・戦績・CD・死亡保護: 本抽出(15s防衛) -> 帰還後 封印書開封・鑑定お宝一括換金・戦績更新＆CD確認 -> fugubot2 死亡保護(自前保護アイテム保持＆戦利品ロスト) -> 後片付け

import crypto from "node:crypto";
import { spawnSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";

export const budgetMs = 9 * 60 * 1000;

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const SEED = 12345;
const TIER1_COST_MINOR = 100_000;
const SINK_ACCOUNT = "system:sink";
const COMMAND_GAP_MS = 1_500;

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
  const full = serverHome.replace(/[\\/]+$/, "");
  const folder = path.basename(full);
  if (full.includes("コピー") || folder.startsWith("26.2 -") || full.includes("26.2 - ")) {
    throw new Error(`refusing production server path ${serverHome}`);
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
  const py = path.join(os.tmpdir(), `fugu-b149-sql-${process.pid}.py`);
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

function countItem(bot, name) {
  return bot.inventory
    .items()
    .filter((item) => item && item.name === name)
    .reduce((sum, item) => sum + item.count, 0);
}

function findItems(bot, pred) {
  return bot.inventory.items().filter((item) => item && pred(item));
}

function isSealedTome(item) {
  if (!item || item.name !== "enchanted_book") return false;
  const blob = itemBlob(item);
  return blob.includes("sealed_skill_tier") || blob.includes("スキル封印書");
}

function isAppraisedArtifact(item) {
  if (!item) return false;
  const blob = itemBlob(item);
  return blob.includes("artifact_id") || blob.includes("鑑定額");
}

function field(line, key) {
  const match = new RegExp(`${key}=([^\\s]+)`).exec(String(line ?? ""));
  return match ? match[1] : null;
}

function vec(bot, x, y, z) {
  const Position = bot.entity.position.constructor;
  return new Position(x, y, z);
}

function dist3(a, b) {
  return Math.hypot(a.x - b.x, a.y - b.y, a.z - b.z);
}

export async function run(ctx) {
  const serverHome = process.env.FUGU_SERVER;
  assertVerify(serverHome);
  const database = path.join(serverHome, "plugins", "FuguCore", "fugu-core.db");

  const lastCmd = new Map();
  const chats = new Map();
  const uuids = {};
  const opHeld = new Set();
  let bot1 = null;
  let bot2 = null;
  let overworldStart = null;
  let overworldStart2 = null;
  let parsedMap = null;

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

  async function command(bot, text, pred, timeoutMs = 20_000) {
    await pause(bot);
    const heard = pred ? ctx.bots.waitMessage(bot, (line) => pred(strip(line)), timeoutMs) : null;
    bot.chat(text);
    return heard ? strip(await heard) : "";
  }

  async function until(label, pred, timeoutMs = 15_000) {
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

  async function untilAccountDelta(accountId, before, delta, ms = 15_000) {
    const deadline = Date.now() + ms;
    let now = before;
    while (Date.now() < deadline) {
      now = accountMinor(accountId);
      if (now - before === delta) return now;
      await ctx.sleep(250);
    }
    throw new Error(`account ${accountId} delta=${now - before} want=${delta}`);
  }

  async function ensureBalanceMinor(bot, minMinor) {
    const current = balanceOf(bot);
    if (current >= minMinor) return current;
    const neededCoins = Math.ceil((minMinor - current) / 100) + 1_000;
    const wasOp = opHeld.has(bot.username);
    await setOp(bot.username, true);
    try {
      const reply = await command(
        bot,
        `/fugu asyncreward ${neededCoins}`,
        (t) => t.includes("asyncreward OK") || t.includes("asyncreward ok") || t.includes("asyncreward 失敗"),
        20_000
      );
      if (/失敗/i.test(reply)) {
        throw new Error(`asyncreward failed for ${bot.username}: ${reply}`);
      }
    } finally {
      if (!wasOp) await setOp(bot.username, false);
    }
    return await untilAccountDelta(playerAccount(uuids[bot.username]), current, neededCoins * 100, 15_000);
  }

  async function closeIfOpen(bot) {
    if (bot && bot.currentWindow) {
      try {
        await bot.closeWindow(bot.currentWindow);
      } catch {
        // already closed
      }
      await ctx.sleep(250);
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
    await closeIfOpen(bot);
    await pause(bot);
    const pending = waitWindowTitle(bot, titleSub, 15_000);
    pending.catch(() => {});
    bot.chat(chatText);
    const win = await pending;
    await ctx.sleep(350);
    return win;
  }

  async function tpInWorld(worldId, bot, x, y, z, yaw = 0, pitch = 0) {
    await rcon(`execute in ${worldId} run tp ${bot.username} ${x} ${y} ${z} ${yaw} ${pitch}`);
    await until(
      `${bot.username} tp ${x},${y},${z}`,
      () => {
        const pos = bot.entity && bot.entity.position;
        return pos && Math.hypot(pos.x - x, pos.y - y, pos.z - z) < 3.5;
      },
      12_000
    );
    await ctx.sleep(300);
  }

  async function readRaidMap(bot) {
    const mark = chatLines(bot).length;
    await pause(bot);
    bot.chat("/raid map");
    await until(
      "raid map output",
      () => {
        const slice = chatLines(bot).slice(mark);
        return slice.some((l) => l.includes("extract=")) && slice.some((l) => l.includes("elevator="));
      },
      15_000
    );
    await ctx.sleep(400);
    const lines = chatLines(bot).slice(mark);
    const header = lines.find((l) => l.includes("floorSepX=") && l.includes("sizeRange="));
    if (!header) throw new Error(`raid map missing header: ${lines.slice(0, 5).join(" | ")}`);
    const floors = Number(field(header, "floors"));
    const floorSepX = Number(field(header, "floorSepX"));
    const sizeRange = String(field(header, "sizeRange") || "8-25").split("-").map(Number);
    const stride = sizeRange[1] || sizeRange[0] || 25;
    const cells = [];
    const elevators = [];
    const chests = [];
    const extracts = [];
    for (const line of lines) {
      if (line.includes("cell=")) {
        const [cx, cz] = field(line, "cell").split(",").map(Number);
        cells.push({
          floor: Number(field(line, "floor")),
          x: cx,
          z: cz,
          type: field(line, "type"),
          links: String(field(line, "links") || "").split(",").filter(Boolean),
        });
      } else if (line.includes("elevator=")) {
        const [ex, ey, ez] = field(line, "elevator").split(",").map(Number);
        elevators.push({
          floor: Number(field(line, "floor")),
          x: ex,
          y: ey,
          z: ez,
          up: field(line, "up") === "true",
          down: field(line, "down") === "true",
        });
      } else if (line.includes("chest=")) {
        const [cx, cy, cz] = field(line, "chest").split(",").map(Number);
        chests.push({
          floor: Number(field(line, "floor")),
          x: cx,
          y: cy,
          z: cz,
          tier: field(line, "tier") || "NONE",
        });
      } else if (line.includes("extract=")) {
        const [px, py, pz] = field(line, "extract").split(",").map(Number);
        extracts.push({
          floor: Number(field(line, "floor")),
          id: field(line, "id"),
          x: px,
          y: py,
          z: pz,
        });
      }
    }
    return { floors, floorSepX, stride, cells, elevators, chests, extracts };
  }

  function cellCenter(map, floor, cx, cz) {
    const mid = Math.floor(map.stride / 2);
    return {
      x: floor * map.floorSepX + cx * map.stride + mid + 0.5,
      y: 65,
      z: cz * map.stride + mid + 0.5,
    };
  }

  function findBossEntity(bot, center) {
    const candidates = Object.values(bot.entities || {}).filter((e) => {
      if (!e || e === bot.entity || !e.position) return false;
      const n = String(e.name || "").toLowerCase();
      const disp = strip(textOf(e.displayName || e.metadata || ""));
      if (!(n === "piglin_brute" || disp.includes("アイアン・ウォーデン"))) return false;
      if (center && Math.hypot(e.position.x - center.x, e.position.z - center.z) > 16) return false;
      return true;
    });
    if (!candidates.length) return null;
    const named = candidates.find((e) => strip(textOf(e.displayName || e.metadata || "")).includes("アイアン・ウォーデン"));
    if (named) return named;
    if (!center) return candidates[0];
    candidates.sort((a, b) => Math.hypot(a.position.x - center.x, a.position.z - center.z) - Math.hypot(b.position.x - center.x, b.position.z - center.z));
    return candidates[0];
  }

  function nearBossPos(bossPos, center) {
    const dx = center.x - bossPos.x;
    const dz = center.z - bossPos.z;
    const len = Math.hypot(dx, dz);
    const ox = len > 0.2 ? (dx / len) * 1.45 : 1.1;
    const oz = len > 0.2 ? (dz / len) * 1.45 : 1.1;
    return { x: bossPos.x + ox, y: bossPos.y, z: bossPos.z + oz };
  }

  try {
    // 1. 準備: 2-Bot 接続、残高確保、CD リセット、非 OP コマンド拒否確認
    await ctx.step(
      "準備・残高確保・非OP拒否確認",
      async () => {
        const pluginsReply = await rcon("plugins");
        for (const req of ["FuguRaid", "FuguCore", "FuguCombat", "FuguCommandHub"]) {
          if (!pluginsReply.includes(req)) {
            throw new Error(`missing required plugin ${req}: ${pluginsReply}`);
          }
        }
        const scan = ctx.log.scanErrors();
        if (scan.fuguOrViaCount > 0) {
          const sample = scan.lines.filter((l) => l.fuguOrVia).slice(0, 3).map((l) => l.text).join(" || ");
          throw new Error(`startup fugu/via errors: ${sample}`);
        }

        bot1 = await ctx.bots.join(BOT1, 90_000);
        bot2 = await ctx.bots.join(BOT2, 90_000);
        attachChat(bot1);
        attachChat(bot2);

        await setOp(BOT1, false);
        await setOp(BOT2, false);
        await rcon("raid end");
        await rcon(`raid resetcd ${BOT1}`);
        await rcon(`raid resetcd ${BOT2}`);

        for (const b of [bot1, bot2]) {
          await rcon(`gamemode survival ${b.username}`);
          await rcon(`clear ${b.username}`);
          await rcon(`effect clear ${b.username}`);
          await rcon(`effect give ${b.username} minecraft:resistance 600 4 true`);
          await rcon(`effect give ${b.username} minecraft:regeneration 600 2 true`);
          await rcon(`item replace entity ${b.username} hotbar.0 with minecraft:diamond_sword`);
        }
        // fugubot2 死亡保護確認用の自前非戦利品アイテム（netherite_shovel）を事前配布
        await rcon(`item replace entity ${BOT2} hotbar.8 with minecraft:netherite_shovel`);
        await until("bot2 self shovel ready", () => countItem(bot2, "netherite_shovel") === 1, 10_000);

        uuids[BOT1] = chooseUuid(bot1);
        uuids[BOT2] = chooseUuid(bot2);
        await ensureBalanceMinor(bot1, 250_000);
        await ensureBalanceMinor(bot2, 250_000);

        // 非 OP での /raid rebuild・/raid resetcd 拒否確認
        const rebuildDeny = await command(bot1, "/raid rebuild", (t) => t.includes("OPのみ"));
        if (!rebuildDeny.includes("OPのみ")) {
          throw new Error(`non-OP /raid rebuild not denied: ${rebuildDeny}`);
        }
        const resetDeny = await command(bot1, `/raid resetcd ${BOT1}`, (t) => t.includes("OPのみ"));
        if (!resetDeny.includes("OPのみ")) {
          throw new Error(`non-OP /raid resetcd not denied: ${resetDeny}`);
        }

        overworldStart = bot1.entity.position.clone();
        overworldStart2 = bot2.entity.position.clone();
        return `bot1=${uuids[BOT1]} bal1=${balanceOf(bot1)} bot2=${uuids[BOT2]} bal2=${balanceOf(bot2)}`;
      },
      180_000
    );

    // 2. ロビー＆パーティ＆2人同時突入（1,000コイン SINK 課金）
    await ctx.step(
      "ロビー＆パーティ＆2人同時突入(1000コインSINK)",
      async () => {
        const menuWin = await openByChat(bot1, "/menu", "ふぐメニュー");
        // B-230: ホームのレイド entry は raid_start（現行 HOME_RECOMMENDED[6]→HOME_SLOTS[6]=32 が期待位置）。
        // ただし HubGui.drawHome は非表示 entry を詰めて配置するため、先行項目が欠けると slot はずれる。
        // よって slot 固定でなくホーム全スロットから探索し、発見 slot を記録する（32 固定では誤 FAIL する）。
        // slot 50 はページ送り(page:next)であり、ホーム(totalPages=1)ではレイドボタンではないためクリックしない。
        const menuSlots = menuWin.slots || [];
        const raidSlot = menuSlots.findIndex(
          (slot) => slot && slot.name === "lodestone" && itemBlob(slot).includes("レイド開始")
        );
        if (raidSlot < 0) {
          throw new Error("/menu home raid_start (レイド開始/lodestone) not found in any slot (expected slot 32 under current HOME_SLOTS)");
        }
        ctx.note(`/menu home raid_start found at slot ${raidSlot} (expected 32 under current HOME_SLOTS)`);
        const pageBtn = menuWin.slots && menuWin.slots[50];
        if (pageBtn && pageBtn.name === "lodestone" && itemBlob(pageBtn).includes("レイド")) {
          throw new Error(`/menu slot 50 must not be the raid button on home: ${JSON.stringify(pageBtn)}`);
        }

        // raid_start はクリックすると /raid start が即実行されるため押さず、表示確認のみ。
        // ロビー GUI は /raid で開く（PT作成前の主導線と矛盾させない）。
        const lobbyWin = await openByChat(bot1, "/raid", "ふぐレイド ロビー");
        await ctx.sleep(300);
        if (!lobbyWin.slots[10] || !lobbyWin.slots[42] || !lobbyWin.slots[44]) {
          throw new Error("RaidLobbyGui expected slots (10,42,44) missing");
        }
        await closeIfOpen(bot1);

        // パーティ作成・招待・参加・Ready
        const createMsg = await command(bot1, "/raid party create", (t) => t.includes("パーティを作成しました"));
        if (!createMsg.includes("パーティを作成")) throw new Error(`party create: ${createMsg}`);

        const inviteHeard = ctx.bots.waitMessage(bot2, (t) => strip(t).includes("招待されました"), 15_000);
        const inviteReply = await command(bot1, `/raid party invite ${BOT2}`, (t) => t.includes("招待しました"));
        if (!inviteReply.includes("招待しました")) throw new Error(`party invite: ${inviteReply}`);
        await inviteHeard;

        const joinMsg = await command(bot2, `/raid party join ${BOT1}`, (t) => t.includes("パーティに参加しました"));
        if (!joinMsg.includes("参加しました")) throw new Error(`party join: ${joinMsg}`);

        const readyMsg = await command(bot2, "/raid party ready", (t) => t.includes("準備完了"));
        if (!readyMsg.includes("準備完了")) throw new Error(`party ready: ${readyMsg}`);

        // 固定シード 12345 指定のため fugubot1 を一時 OP にして開始（bot2 は非 OP のまま）
        await setOp(BOT1, true);
        const bal1Before = balanceOf(bot1);
        const bal2Before = balanceOf(bot2);
        const sinkBefore = sinkMinor();

        const entered1 = ctx.bots.waitMessage(bot1, (t) => strip(t).includes("レイドラン開始"), 60_000);
        const entered2 = ctx.bots.waitMessage(bot2, (t) => strip(t).includes("レイドラン開始"), 60_000);
        bot1.chat(`/raid start tier1 ${SEED}`);
        await entered1;
        await entered2;
        await ctx.sleep(600);

        await untilAccountDelta(playerAccount(uuids[BOT1]), bal1Before, -TIER1_COST_MINOR);
        await untilAccountDelta(playerAccount(uuids[BOT2]), bal2Before, -TIER1_COST_MINOR);
        await untilAccountDelta(SINK_ACCOUNT, sinkBefore, TIER1_COST_MINOR * 2);

        return `entered 2 bots; sink=+${TIER1_COST_MINOR * 2} minor`;
      },
      120_000
    );

    // 3. 空間・保護・リフト検証
    await ctx.step(
      "空間(2F/BOSS_ARENA)・コマンド遮断・1Fリフト2秒チャージ",
      async () => {
        await ctx.sleep(1_800);
        await bot1.look(0, 0, true);
        await ctx.sleep(200);
        await ctx.shot(bot1, "entrance");

        parsedMap = await readRaidMap(bot1);
        if (parsedMap.floors !== 2) {
          throw new Error(`expected Tier 1 floors=2, got ${parsedMap.floors}`);
        }
        const bossArena = parsedMap.cells.find((c) => c.floor === 1 && c.type === "BOSS_ARENA");
        if (!bossArena) {
          throw new Error("BOSS_ARENA missing on floor 1 in /raid map");
        }
        const lift1 = parsedMap.elevators.find((e) => e.floor === 0 && e.up);
        if (!lift1) {
          throw new Error("1F upward elevator missing in /raid map");
        }

        // レイド中 /bag & /shop 遮断確認
        const bagBlock = await command(bot1, "/bag", (t) => t.includes("レイド中はそのコマンドを使用できません"));
        if (!bagBlock.includes("使用できません")) throw new Error(`/bag not blocked: ${bagBlock}`);
        const shopBlock = await command(bot2, "/shop", (t) => t.includes("レイド中はそのコマンドを使用できません"));
        if (!shopBlock.includes("使用できません")) throw new Error(`/shop not blocked: ${shopBlock}`);

        // 1F リフト盤付近へ移動し、ジャンプ/しゃがみでは移動しないことを確認
        await tpInWorld("minecraft:fugu_raid", bot1, lift1.x + 0.5, lift1.y + 1, lift1.z - 1.2, 0, 35);
        bot1.setControlState("jump", true);
        await ctx.sleep(350);
        bot1.setControlState("jump", false);
        await ctx.sleep(450);
        bot1.setControlState("sneak", true);
        await ctx.sleep(500);
        bot1.setControlState("sneak", false);
        await ctx.sleep(350);
        if (bot1.entity.position.x >= parsedMap.floorSepX * 0.5) {
          throw new Error(`lift triggered unexpectedly on jump/sneak: x=${bot1.entity.position.x}`);
        }

        // 位置を再整列して右クリック 2 秒チャージで 2F へ
        await tpInWorld("minecraft:fugu_raid", bot1, lift1.x + 0.5, lift1.y + 1, lift1.z - 1.2, 0, 35);
        await ctx.sleep(1_100);
        const padBlock = bot1.blockAt(vec(bot1, lift1.x, lift1.y, lift1.z)) || bot1.blockAt(vec(bot1, lift1.x, lift1.y - 1, lift1.z));
        if (!padBlock) {
          throw new Error(`lift block not loaded at ${lift1.x},${lift1.y},${lift1.z}`);
        }
        await bot1.lookAt(vec(bot1, lift1.x + 0.5, lift1.y + 0.1, lift1.z + 0.5), true);
        await bot1.activateBlock(padBlock);
        await until(
          "lift teleport to 2F",
          () => bot1.entity && bot1.entity.position.x >= parsedMap.floorSepX - 16,
          8_000
        );
        await ctx.sleep(1_500);
        await bot1.look(0, 0, true);
        await ctx.sleep(200);
        await ctx.shot(bot1, "floor2-lift");
        return `lift=${lift1.x},${lift1.y},${lift1.z} -> 2F x=${bot1.entity.position.x.toFixed(1)}`;
      },
      90_000
    );

    // 4. ボス戦＆1%個別封印書＆レイド内開封拒否
    await ctx.step(
      "ボス討伐・両名1%封印書獲得・レイド内開封拒否",
      async () => {
        const bossCell = parsedMap.cells.find((c) => c.floor === 1 && c.type === "BOSS_ARENA");
        const bc = cellCenter(parsedMap, 1, bossCell.x, bossCell.z);

        await rcon(`effect give ${BOT1} minecraft:strength 120 100 true`);
        await rcon(`effect give ${BOT2} minecraft:strength 120 100 true`);
        await tpInWorld("minecraft:fugu_raid", bot1, bc.x - 4.8, bc.y, bc.z - 2.0, -70, 0);
        await tpInWorld("minecraft:fugu_raid", bot2, bc.x - 6.5, bc.y, bc.z + 6.5, -45, 0);

        const boss = await until("boss entity visible", () => findBossEntity(bot1, bc), 15_000);
        await ctx.sleep(900);
        const bossNow = findBossEntity(bot1, bc) || boss;
        const distNow = dist3(bot1.entity.position, bossNow.position);
        if (distNow < 3.5 || distNow > 8.5) {
          const awayX = bossNow.position.x >= bc.x ? bc.x - 4.8 : bc.x + 4.8;
          const awayZ = bossNow.position.z >= bc.z ? bc.z - 2.5 : bc.z + 2.5;
          await tpInWorld("minecraft:fugu_raid", bot1, awayX, bc.y, awayZ, 0, 0);
          await ctx.sleep(300);
        }
        const bossAim = findBossEntity(bot1, bc) || bossNow;
        await bot1.lookAt(bossAim.position.offset(0, 1.1, 0), true);
        await ctx.sleep(350);
        await ctx.shot(bot1, "boss-arena");

        const tome1Msg = ctx.bots.waitMessage(bot1, (t) => strip(t).includes("秘伝スキル封印書"), 45_000);
        const tome2Msg = ctx.bots.waitMessage(bot2, (t) => strip(t).includes("秘伝スキル封印書"), 45_000);

        bot1.setQuickBarSlot(0);
        bot2.setQuickBarSlot(0);
        let lastBossPos = boss.position.clone();

        // bot1 が近接射程内（約 1.5m）へ詰めて先に 3 発当て、>= 1% を確実に刻む
        for (let i = 0; i < 3; i += 1) {
          const b = findBossEntity(bot1, bc);
          if (!b) break;
          lastBossPos = b.position.clone();
          const p1 = nearBossPos(b.position, bc);
          await tpInWorld("minecraft:fugu_raid", bot1, p1.x, p1.y, p1.z, 0, 0);
          const bNow = findBossEntity(bot1, bc) || b;
          await bot1.lookAt(bNow.position.offset(0, 1.2, 0), true);
          bot1.attack(bNow);
          await ctx.sleep(650);
        }
        // bot2 が追撃して討伐まで殴る
        for (let i = 0; i < 35; i += 1) {
          const b2 = findBossEntity(bot2, bc);
          if (!b2) break;
          lastBossPos = b2.position.clone();
          const p2 = nearBossPos(b2.position, bc);
          await tpInWorld("minecraft:fugu_raid", bot2, p2.x, p2.y, p2.z, 135, 0);
          const b2Now = findBossEntity(bot2, bc) || b2;
          await bot2.lookAt(b2Now.position.offset(0, 1.2, 0), true);
          bot2.attack(b2Now);
          await ctx.sleep(650);
        }
        await tome1Msg;
        await tome2Msg;

        await until("bot1 boss sealed tome", () => findItems(bot1, isSealedTome).length >= 1, 10_000);
        await until("bot2 boss sealed tome", () => findItems(bot2, isSealedTome).length >= 1, 10_000);

        // ボスドロップのお宝回収（討伐地点＆中央を巡回し、未所持ならチェストから確実に回収）
        await tpInWorld("minecraft:fugu_raid", bot1, lastBossPos.x, lastBossPos.y, lastBossPos.z, 0, 0);
        await ctx.sleep(1_200);
        if (findItems(bot1, isAppraisedArtifact).length === 0) {
          await tpInWorld("minecraft:fugu_raid", bot1, bc.x, bc.y, bc.z, 0, 0);
          await ctx.sleep(800);
        }
        if (findItems(bot1, isAppraisedArtifact).length === 0) {
          const orderedChests = [
            ...parsedMap.chests.filter((c) => c.floor === 1),
            ...parsedMap.chests.filter((c) => c.floor !== 1),
          ];
          for (const chestSpec of orderedChests) {
            if (findItems(bot1, isAppraisedArtifact).length >= 1) break;
            await tpInWorld("minecraft:fugu_raid", bot1, chestSpec.x + 0.5, chestSpec.y + 1, chestSpec.z + 0.5, 0, 75);
            const chestBlock = bot1.blockAt(vec(bot1, chestSpec.x, chestSpec.y, chestSpec.z));
            if (!chestBlock) continue;
            try {
              const win = await bot1.openContainer(chestBlock);
              await ctx.sleep(300);
              const artSlot = (win.slots || []).slice(0, 27).find((s) => isAppraisedArtifact(s));
              if (artSlot) {
                await win.withdraw(artSlot.type, null, artSlot.count);
              }
              await win.close();
              await ctx.sleep(300);
            } catch {
              await closeIfOpen(bot1);
            }
          }
        }
        await until("bot1 has appraised artifact", () => findItems(bot1, isAppraisedArtifact).length >= 1, 10_000);

        // レイド内での封印書右クリック開封拒否確認（空中右クリック確定のため上向き）
        const tome = findItems(bot1, isSealedTome)[0];
        await bot1.equip(tome, "hand");
        await bot1.look(0, 0.9, true);
        await ctx.sleep(250);
        const denyHeard = ctx.bots.waitMessage(bot1, (t) => strip(t).includes("脱出成功後に開封できます"), 10_000);
        bot1.activateItem();
        await denyHeard;
        if (findItems(bot1, isSealedTome).length < 1) {
          throw new Error("sealed tome was consumed inside raid");
        }
        return `tomes: bot1=${findItems(bot1, isSealedTome).length}, bot2=${findItems(bot2, isSealedTome).length}; artifacts1=${findItems(bot1, isAppraisedArtifact).length}`;
      },
      120_000
    );

    // 5. 本抽出(15秒防衛) -> 帰還後 封印書開封・鑑定お宝一括換金・戦績＆CD・bot2死亡保護
    await ctx.step(
      "本抽出防衛・封印書開封・ロビー換金・戦績CD・死亡保護",
      async () => {
        const primary = parsedMap.extracts.find((e) => e.id === "primary") || parsedMap.extracts[0];
        if (!primary) throw new Error("primary extract missing in /raid map");

        let extractedDone = false;
        const extractedMsg = ctx.bots
          .waitMessage(bot1, (t) => strip(t).includes("抽出成功！"), 40_000)
          .then((m) => {
            extractedDone = true;
            return m;
          });
        await tpInWorld("minecraft:fugu_raid", bot1, primary.x + 0.5, primary.y, primary.z - 2.5, 0, 10);
        await bot1.lookAt(vec(bot1, primary.x + 0.5, primary.y + 0.5, primary.z + 0.5), true);
        await ctx.sleep(1_800);
        await bot1.lookAt(vec(bot1, primary.x + 0.5, primary.y + 0.5, primary.z + 0.5), true);
        await ctx.shot(bot1, "extract");
        const keepCenter = (async () => {
          while (!extractedDone) {
            await ctx.sleep(1_000);
            if (extractedDone) break;
            const pos = bot1.entity && bot1.entity.position;
            if (!pos) continue;
            if (Math.hypot(pos.x - overworldStart.x, pos.z - overworldStart.z) < 40) break;
            if (Math.hypot(pos.x - (primary.x + 0.5), pos.z - (primary.z + 0.5)) > 3.2) {
              await rcon(`execute in minecraft:fugu_raid run tp ${BOT1} ${primary.x + 0.5} ${primary.y} ${primary.z - 2.5} 0 10`);
            }
          }
        })();
        try {
          await extractedMsg;
        } finally {
          extractedDone = true;
          await keepCenter;
        }
        await until(
          "bot1 returned to overworld",
          () => bot1.entity && Math.hypot(bot1.entity.position.x - overworldStart.x, bot1.entity.position.z - overworldStart.z) < 40,
          15_000
        );
        await ctx.sleep(500);

        // ① 帰還後 封印書開封成功（空中右クリック確定のため上向き）
        const tome = findItems(bot1, isSealedTome)[0];
        if (!tome) throw new Error("extracted sealed tome missing in overworld");
        await bot1.equip(tome, "hand");
        await bot1.look(0, 0.9, true);
        await ctx.sleep(250);
        const openedMsg = ctx.bots.waitMessage(bot1, (t) => strip(t).includes("[スキル封印書 開封]"), 15_000);
        bot1.activateItem();
        const skillLine = await openedMsg;
        ctx.note(`tome opened -> ${skillLine}`);

        // ② 脱出済み鑑定アーティファクトのロビー一括換金
        const balBeforeSell = balanceOf(bot1);
        const lobbyForSell = await openByChat(bot1, "/raid", "ふぐレイド ロビー");
        const sellBtn = lobbyForSell.slots[44];
        if (!sellBtn || sellBtn.name !== "gold_ingot") {
          throw new Error(`expected gold_ingot sell button at slot 44, got ${sellBtn && sellBtn.name}`);
        }
        const soldMsg = ctx.bots.waitMessage(bot1, (t) => strip(t).includes("[レイド鑑定換金]"), 15_000);
        await bot1.clickWindow(44, 0, 0);
        const soldLine = await soldMsg;
        ctx.note(`artifacts sold -> ${soldLine}`);
        await until("balance increased after artifact exchange", () => balanceOf(bot1) > balBeforeSell, 15_000);
        await closeIfOpen(bot1);

        // ③ 戦績更新＆ロビー CD 表示確認
        const lobbyStats = await openByChat(bot1, "/raid", "ふぐレイド ロビー");
        const tier1Lore = itemBlob(lobbyStats.slots[10] || lobbyStats.slots[11]);
        if (!tier1Lore.includes("CD残り")) {
          throw new Error(`expected Tier 1 cooldown in lobby lore: ${tier1Lore}`);
        }
        const statsPromise = waitWindowTitle(bot1, "ふぐレイド 戦績・ランキング", 15_000);
        statsPromise.catch(() => {});
        await bot1.clickWindow(33, 0, 0);
        const statsWin = await statsPromise;
        await ctx.sleep(300);
        const personalBlob = itemBlob(statsWin.slots[13]);
        if (!personalBlob.includes("脱出成功") || !personalBlob.includes("ボス討伐数")) {
          throw new Error(`unexpected personal stats lore: ${personalBlob}`);
        }
        await closeIfOpen(bot1);

        // ④ fugubot2 死亡保護テスト（bot1 は既に抽出済みなので bot2 が最後の生存参加者 → 即座に死亡精算＆ラン終了）
        if (countItem(bot2, "netherite_shovel") !== 1 || findItems(bot2, isSealedTome).length < 1) {
          throw new Error("bot2 pre-death inventory mismatch");
        }
        const deathMsg = ctx.bots.waitMessage(bot2, (t) => strip(t).includes("レイド内で死亡しました") && strip(t).includes("保護されました"), 20_000);
        await rcon(`effect clear ${BOT2}`);
        await rcon(`kill ${BOT2}`);
        await deathMsg;
        await until(
          "bot2 returned after raid death",
          () => bot2.entity && Math.hypot(bot2.entity.position.x - overworldStart2.x, bot2.entity.position.z - overworldStart2.z) < 40,
          15_000
        );
        await ctx.sleep(600);
        if (countItem(bot2, "netherite_shovel") !== 1) {
          throw new Error("bot2 self-owned netherite_shovel was NOT protected on raid death!");
        }
        if (findItems(bot2, isSealedTome).length !== 0) {
          throw new Error("bot2 raid_loot sealed tome was NOT lost on raid death!");
        }

        // ⑤ ラン完全終了後にパーティ離脱し、クールダウン拒否を確認
        await command(bot1, "/raid party leave", (t) => t.includes("パーティ") || t.includes("離脱") || t.includes("解散"));
        await ctx.sleep(400);
        const cdReject = await command(bot1, "/raid start tier1", (t) => t.includes("クールダウン中です"));
        if (!cdReject.includes("クールダウン中です")) {
          throw new Error(`expected cooldown reject on /raid start tier1, got: ${cdReject}`);
        }

        // 後片付け
        await rcon("raid end");
        await rcon(`raid resetcd ${BOT1}`);
        await rcon(`raid resetcd ${BOT2}`);
        await setOp(BOT1, false);
        await setOp(BOT2, false);
        return `opened=${skillLine}; sold=${soldLine}; balDelta=+${balanceOf(bot1) - balBeforeSell}; deathProtect=OK`;
      },
      150_000
    );
  } finally {
    try {
      await rcon("raid end");
      await rcon(`raid resetcd ${BOT1}`);
      await rcon(`raid resetcd ${BOT2}`);
      await rcon(`effect clear ${BOT1}`);
      await rcon(`effect clear ${BOT2}`);
      await rcon(`clear ${BOT1}`);
      await rcon(`clear ${BOT2}`);
      await setOp(BOT1, false);
      await setOp(BOT2, false);
    } catch {
      // best-effort cleanup
    }
  }
}
