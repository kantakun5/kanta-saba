// B-268: 精錬・生活職Lv10/30解禁（ボス料理/王殺し霊薬/砥石・補強）・ボス加工XP・D021是正の2-Botライブ検証。
// Bots: fugubot1 & fugubot2 only (human OP names forbidden).
//
// 前提 / 検証導線（いずれも実コードで確認済み。ライブ実行は指揮官がスロット予約後に行う）:
// - configSwaps で検証スロットの3ゲートを一時ONする（boss-dishes / boss-potions / boss-tools）。
//   終了時の設定ファイル復元は live-test.ps1 ハーネス（SHA-256バイト一致）が行う。
// - 生活職レベル設定/確認は FuguLife の検証専用管理コマンド `/lifeadmin`（権限 fugu.life.admin、既定OP）。
//   status（全職 lv/xp＋メイン職を1行出力）/ setlevel（オンライン対象のみ・1..100検証・単一ライタ経由）/
//   giveboss（PDC付き生残滓/精錬残滓を本番生成と同形式で付与）。ユーザー名バイパスは無い（権限のみ）。
// - `/cook admin status` の dishes= はゲート可視数（ゲートONで44・OFFで40）を表示する。
// - 解禁の実証は一般プレイヤー操作で行う: 作業台クラフト（精錬・砥石）、大釜調理（氷結の冷製スープ）、
//   石窯ステーションへの精錬残滓投入（灰燼・Lv29拒否/Lv30許可）、3D錬金炉への投入と自動攪拌醸造（王殺しの守り・深淵Lv29/30）。
// - XPは各工程の前後で /lifeadmin status の totalXp を比較し（メイン職は+20%、非メインは作業XP×0.5（B-284）として補正。xp繰り越しは setlevel 直後で0前提）、
//   life.db 上の boss_* 親レコードが JOB_XP のみ単一行・コイン/依頼/ルーン予約なし・LIFE_PAY行なしを検証する。
// - D021: 通常世界での錬金炉設置成功（本シナリオの醸造ステップ）と、fugu_hunt_arena での設置拒否
//   （チャット文言・未消費・BARRIERなし）をRCON連携で確認する。
// - 再現性: レベルは毎回 setlevel で明示設定する。クッキングステーションは開始時 clearstations、
//   終了時 finally で炉撤去・プラットフォーム消去・インベントリ消去・arena床復元・自動攪拌設定の復元を行う。

import { spawnSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";

export const budgetMs = 18 * 60 * 1000;

export const configSwaps = [
  { target: "plugins/FuguCooking/config.yml", overlay: "overlays/b268-cooking-boss-dishes.yml" },
  { target: "plugins/FuguPotions/config.yml", overlay: "overlays/b268-potions-boss.yml" },
  { target: "plugins/FuguCrafting/config.yml", overlay: "overlays/b268-crafting-boss-tools.yml" },
];

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const COMMAND_GAP_MS = 11_000;
const PDC_REFINED = "fugu_bosslife:refined_id";
const PDC_DISH = "fugu_cooking:dish_id";
const PDC_INGREDIENT = "fugu_cooking:ingredient_id";
const PDC_POTION_KIND = "fugupotions:kind";
const PDC_TOOL_ID = "fugu_bosslife:tool_id";

// LifeJobKey stable ids (LifeSkillService.LifeJobKey ordinal == stableId).
const JOB = { MINER: 0, HARVESTER_CHEF: 1, ANGLER: 2, BLACKSMITH: 3, ALCHEMIST: 4, ARCHITECT: 5, EXPLORER: 6 };

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

function extractComponentText(node) {
  if (node == null) return "";
  if (typeof node === "string") return node;
  if (typeof node === "number" || typeof node === "boolean") return String(node);
  if (Array.isArray(node)) return node.map(extractComponentText).join("");
  if (typeof node === "object") {
    if (typeof node.type === "string" && "value" in node && !("text" in node) && !("extra" in node)) {
      return extractComponentText(node.value);
    }
    if (typeof node.toString === "function" && node.toString !== Object.prototype.toString) {
      const s = node.toString();
      if (s && s !== "[object Object]") return s;
    }
    let out = "";
    if ("text" in node) out += extractComponentText(node.text);
    if ("" in node) out += extractComponentText(node[""]);
    if ("translate" in node && !out) out += extractComponentText(node.translate);
    if ("with" in node) out += extractComponentText(node.with);
    if ("extra" in node) out += extractComponentText(node.extra);
    if (out) return out;
    try {
      return JSON.stringify(node);
    } catch {
      return "";
    }
  }
  return "";
}

function assertVerify(serverHome) {
  if (!serverHome) throw new Error("FUGU_SERVER is not set");
  const folder = path.basename(serverHome.replace(/[\\/]+$/, ""));
  if (
    serverHome.includes("コピー") ||
    serverHome.includes("26.2 - ") ||
    !(folder === "26.2" || /^slot-[1-9]\d*$/.test(folder) || /^b238-ephemeral(?:-[a-z0-9]+)+$/i.test(folder))
  ) {
    throw new Error(`refusing non-verify server path: ${serverHome}`);
  }
}

function passed(reply) {
  const raw = strip(reply);
  return /passed|成功/i.test(raw) && !/failed|失敗/i.test(raw);
}

function parseEntityCount(raw) {
  const text = strip(raw);
  if (/failed|失敗|No entity/i.test(text)) return 0;
  const m = text.match(/count:\s*(\d+)/i);
  if (m) return Number(m[1]);
  return passed(text) ? 1 : 0;
}

// Read-only SQLite query via python (same pattern as b245b-life-slice3.mjs).
function sqlJson(db, sql, params = []) {
  const script = [
    "import sqlite3, json, sys, time",
    "db, sql, params = sys.argv[1], sys.argv[2], json.loads(sys.argv[3])",
    'uri = "file:" + db + "?mode=ro"',
    "last = 'sqlite'",
    "for attempt in range(8):",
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
  const py = path.join(os.tmpdir(), `fugu-b268-sql-${process.pid}.py`);
  fs.writeFileSync(py, script, "utf8");
  try {
    const res = spawnSync("python", [py, db.replaceAll("\\", "/"), sql, JSON.stringify(params)], {
      encoding: "utf8",
      windowsHide: true,
    });
    if (res.status !== 0) {
      throw new Error((res.stderr || res.stdout || "sql failed").trim().slice(0, 400));
    }
    return JSON.parse(res.stdout || "[]");
  } finally {
    try {
      fs.unlinkSync(py);
    } catch {
      // ignore temp cleanup failure
    }
  }
}

function botUuid(name) {
  const res = spawnSync(
    "python",
    [
      "-c",
      "import hashlib,uuid,sys\nd=bytearray(hashlib.md5(('OfflinePlayer:'+sys.argv[1]).encode()).digest());d[6]=(d[6]&0x0f)|0x30;d[8]=(d[8]&0x3f)|0x80;print(uuid.UUID(bytes=bytes(d)))",
      name,
    ],
    { encoding: "utf8", windowsHide: true }
  );
  if (res.status !== 0) throw new Error("offline uuid failed: " + (res.stderr || res.stdout));
  return res.stdout.trim();
}

export async function run(ctx) {
  const serverHome = process.env.FUGU_SERVER;
  assertVerify(serverHome);
  const lifeDb = path.join(serverHome, "plugins", "FuguLife", "life.db");
  const combatPlayersYml = path.join(serverHome, "plugins", "FuguCombat", "players.yml");
  const uuid1 = botUuid(BOT1);
  const uuid2 = botUuid(BOT2);

  const bots = {};
  const msgLogs = new Map();
  const lastChatAt = new Map();
  let platform = null;
  let forceload = null;
  let placeSeq = 1;
  let digSeq = 1;
  let cleanupHandlers = [];
  let furnacePlaced = false;
  let furnacePos = null;
  let arenaTouched = false;
  let autoStirChanged = false;
  let baselineLifeXp = null;
  const baselineBossParents = new Map(); // `${uuid}|${actionKey}|${jobId}` -> Set(canonical ids)
  const checkedBossParents = new Set();

  async function rcon(command) {
    return strip(await ctx.rcon.command(command));
  }

  function lQuery(sql, params = []) {
    return sqlJson(lifeDb, sql, params);
  }

  function lifeXpValues() {
    if (!fs.existsSync(combatPlayersYml)) return [];
    const yml = fs.readFileSync(combatPlayersYml, "utf8");
    return [...yml.matchAll(/life-xp:\s*(\d+)/g)].map((m) => Number(m[1]));
  }

  function attachMessageLog(bot) {
    const entries = [];
    const seenRecent = [];
    function pushText(raw) {
      const text = strip(raw);
      if (!text) return;
      const now = Date.now();
      if (seenRecent.some((x) => x.text === text && now - x.at < 80)) return;
      seenRecent.push({ text, at: now });
      if (seenRecent.length > 20) seenRecent.shift();
      entries.push(text);
    }
    function onMsg(msg) {
      pushText(msg);
    }
    function onJsonMsg(jsonMsg) {
      try {
        pushText(extractComponentText(jsonMsg));
      } catch {
        // ignore malformed message
      }
    }
    function onActionBar(jsonMsg) {
      try {
        pushText(extractComponentText(jsonMsg));
      } catch {
        // ignore malformed actionBar
      }
    }
    function onRawActionBar(pkt) {
      try {
        pushText(extractComponentText(pkt?.text ?? pkt));
      } catch {
        // ignore malformed action_bar packet
      }
    }
    bot.on("messagestr", onMsg);
    bot.on("message", onJsonMsg);
    bot.on("actionBar", onActionBar);
    if (bot._client && typeof bot._client.on === "function") {
      bot._client.on("action_bar", onRawActionBar);
    }
    msgLogs.set(bot.username, entries);
    cleanupHandlers.push(() => {
      bot.removeListener("messagestr", onMsg);
      bot.removeListener("message", onJsonMsg);
      bot.removeListener("actionBar", onActionBar);
      if (bot._client && typeof bot._client.removeListener === "function") {
        bot._client.removeListener("action_bar", onRawActionBar);
      }
    });
  }

  function markMessages(bot) {
    return (msgLogs.get(bot.username) || []).length;
  }

  function messagesSince(bot, mark) {
    return (msgLogs.get(bot.username) || []).slice(mark);
  }

  async function waitMessageSince(bot, mark, predicate, label, timeoutMs = 12_000) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      const hit = messagesSince(bot, mark).find((line) => predicate(line));
      if (hit) return hit;
      await ctx.sleep(100);
    }
    const recent = messagesSince(bot, mark).slice(-8).join(" | ");
    throw new Error(`timeout waiting for ${label} on ${bot.username}; saw=[${recent}]`);
  }

  // Bot chat commands must stay >= COMMAND_GAP_MS apart (b187 pattern, used only for /alchemy).
  async function playerCommand(bot, text, predicate, label, timeoutMs = 20_000) {
    const nextAt = (lastChatAt.get(bot.username) || 0) + COMMAND_GAP_MS;
    const waitMs = nextAt - Date.now();
    if (waitMs > 0) await ctx.sleep(waitMs);
    lastChatAt.set(bot.username, Date.now());
    const mark = markMessages(bot);
    bot.chat(text);
    return waitMessageSince(bot, mark, predicate, label || text, timeoutMs);
  }

  async function until(label, fn, timeoutMs = 15_000, intervalMs = 150) {
    const deadline = Date.now() + timeoutMs;
    let lastErr = "";
    while (Date.now() < deadline) {
      try {
        const val = await fn();
        if (val) return val;
      } catch (err) {
        lastErr = err && err.message ? err.message : String(err);
      }
      await ctx.sleep(intervalMs);
    }
    throw new Error(`timeout waiting for ${label}${lastErr ? `: ${lastErr}` : ""}`);
  }

  function vec(bot, x, y, z) {
    const Sample = bot.entity.position.constructor;
    return new Sample(x, y, z);
  }

  function countItem(bot, name) {
    return bot.inventory
      .items()
      .filter((it) => it && it.name === name)
      .reduce((sum, it) => sum + it.count, 0);
  }

  function totalInventoryCount(bot) {
    return bot.inventory.items().reduce((sum, it) => sum + (it ? it.count : 0), 0);
  }

  function itemText(item) {
    if (!item) return "";
    const parts = [
      String(item.name ?? ""),
      extractComponentText(item.customName),
      extractComponentText(item.displayName),
      extractComponentText(item.lore),
      extractComponentText(item.nbt),
      JSON.stringify(item.customName ?? ""),
      JSON.stringify(item.lore ?? ""),
    ];
    try {
      parts.push(JSON.stringify(item).slice(0, 6000));
    } catch {
      // circular item graph — explicit fields above are enough
    }
    return strip(parts.join("\n"));
  }

  function stacksMatchingText(bot, needle) {
    return bot.inventory.items().filter((it) => it && itemText(it).includes(needle));
  }

  function countMatchingText(bot, needle) {
    return stacksMatchingText(bot, needle).reduce((sum, it) => sum + it.count, 0);
  }

  async function readItemPdcKey(botName, itemId, pdcKey) {
    return rcon(
      `data get entity ${botName} Inventory[{id:"minecraft:${itemId}"}].components."minecraft:custom_data".PublicBukkitValues."${pdcKey}"`
    );
  }

  function nbtSlotForMineflayerSlot(slot) {
    if (slot >= 36 && slot <= 44) return slot - 36;
    if (slot >= 9 && slot <= 35) return slot;
    if (slot >= 5 && slot <= 8) return 100 + (slot - 5);
    return null;
  }

  async function inventoryHasPdc(bot, pdcKey, expectedId) {
    const stacks = bot.inventory.items().filter(Boolean);
    const seen = [];
    for (const name of [...new Set(stacks.map((s) => s.name))]) {
      const out = await readItemPdcKey(bot.username, name, pdcKey);
      seen.push(`${name}:${out.slice(0, 160)}`);
      if (out.includes(expectedId)) return { found: true, last: seen.join(" | ") };
    }
    for (const stack of stacks) {
      const nbtSlot = nbtSlotForMineflayerSlot(stack.slot);
      if (nbtSlot === null) continue;
      const out = await rcon(
        `data get entity ${bot.username} Inventory[{Slot:${nbtSlot}b}].components."minecraft:custom_data".PublicBukkitValues."${pdcKey}"`
      );
      seen.push(`slot${stack.slot}/${stack.name}:${out.slice(0, 160)}`);
      if (out.includes(expectedId)) return { found: true, last: seen.join(" | ") };
    }
    return { found: false, last: seen.join(" | ") };
  }

  async function heldPdcValue(bot, pdcKey) {
    return rcon(
      `data get entity ${bot.username} SelectedItem.components."minecraft:custom_data".PublicBukkitValues."${pdcKey}"`
    );
  }

  async function waitItem(bot, name, minCount = 1, timeoutMs = 8_000) {
    return until(
      `${bot.username} item ${name}x${minCount}`,
      () => (countItem(bot, name) >= minCount ? bot.inventory.items().find((it) => it && it.name === name) : null),
      timeoutMs,
      120
    );
  }

  async function equipStack(bot, item) {
    if (item.slot >= 36 && item.slot <= 44) {
      bot.setQuickBarSlot(item.slot - 36);
    } else {
      await bot.equip(item, "hand");
    }
    await until(
      `${bot.username} holding ${item.name}`,
      async () => {
        const held = await rcon(`data get entity ${bot.username} SelectedItem.id`);
        return held.includes(`minecraft:${item.name}`);
      },
      4_000,
      120
    );
    return item;
  }

  async function equipItem(bot, itemName) {
    const item = await waitItem(bot, itemName, 1, 8_000);
    return equipStack(bot, item);
  }

  // Equip the stack whose PDC matches (display-name candidates first, then all stacks).
  async function equipCustomByPdc(bot, pdcKey, expectedId, displayNeedle, label) {
    const byText = stacksMatchingText(bot, displayNeedle);
    const candidates = [];
    const seenSlots = new Set();
    for (const item of [...byText, ...bot.inventory.items()]) {
      if (!item || seenSlots.has(item.slot)) continue;
      seenSlots.add(item.slot);
      candidates.push(item);
    }
    if (candidates.length === 0) {
      throw new Error(`${label}: no inventory stack to equip on ${bot.username}`);
    }
    let lastHeld = "";
    for (const candidate of candidates) {
      try {
        await equipStack(bot, candidate);
      } catch {
        continue;
      }
      lastHeld = await heldPdcValue(bot, pdcKey);
      if (lastHeld.includes(expectedId)) return candidate;
    }
    throw new Error(
      `${label}: could not equip stack with ${pdcKey}=${expectedId} on ${bot.username}; last held=[${lastHeld.slice(0, 300)}] candidates=${candidates.length}`
    );
  }

  async function selectEmptyHotbarSlot(bot) {
    for (let slot = 0; slot < 9; slot += 1) {
      const invItem = bot.inventory.slots[36 + slot];
      if (!invItem) {
        bot.setQuickBarSlot(slot);
        await until(
          `${bot.username} empty hand`,
          async () => {
            const held = await rcon(`data get entity ${bot.username} SelectedItem.id`);
            return !held.includes("minecraft:");
          },
          3_500,
          120
        );
        return slot;
      }
    }
    throw new Error(`${bot.username} has no empty hotbar slot`);
  }

  async function tpBot(bot, x, y, z, yaw = 0, pitch = 0) {
    bot.physicsEnabled = false;
    await rcon(`tp ${bot.username} ${x} ${y} ${z} ${yaw} ${pitch}`);
    await until(
      `tp ${bot.username}`,
      () => {
        const p = bot.entity && bot.entity.position;
        return p && Math.hypot(p.x - x, p.z - z) <= 1.2 && Math.abs(p.y - y) <= 1.5;
      },
      6_000,
      120
    );
  }

  async function waitBlock(bot, x, y, z, name, timeoutMs = 8_000) {
    return until(
      `block (${x},${y},${z}) == ${name}`,
      () => {
        const b = bot.blockAt(vec(bot, x, y, z));
        return b && b.name === name ? b : null;
      },
      timeoutMs,
      120
    );
  }

  function writeBlockPlace(bot, x, y, z, direction = 1, cursorY = 1.0) {
    placeSeq += 1;
    bot._client.write("block_place", {
      hand: "main_hand",
      location: { x, y, z },
      direction,
      cursorX: 0.5,
      cursorY,
      cursorZ: 0.5,
      insideBlock: false,
      worldBorderHit: false,
      sequence: placeSeq,
    });
  }

  async function sneakOn(bot) {
    bot.physicsEnabled = true;
    bot.setControlState("sneak", true);
    await ctx.sleep(320);
  }

  async function sneakOff(bot) {
    bot.setControlState("sneak", false);
    await ctx.sleep(200);
    bot.physicsEnabled = false;
  }

  function findInteractionNear(bot, x, y, z, timeoutMs = 8_000) {
    return until(
      `interaction entity near (${x},${y},${z})`,
      () =>
        Object.values(bot.entities).find(
          (e) =>
            e &&
            e !== bot.entity &&
            String(e.name || "").toLowerCase().includes("interaction") &&
            e.position &&
            Math.hypot(e.position.x - x, e.position.z - z) < 2.2 &&
            Math.abs(e.position.y - y) < 2.2
        ),
      timeoutMs,
      120
    );
  }

  async function findFreePlatformSpot(bot) {
    const spots = [
      [25400, 200, 25400],
      [25400, 180, 25400],
      [25400, 220, 25400],
      [24800, 200, 24800],
    ];
    for (const [x, y, z] of spots) {
      await tpBot(bot, x + 0.5, y, z + 0.5);
      await ctx.sleep(350);
      const checks = await Promise.all([
        rcon(`execute at ${bot.username} if block ~ ~-1 ~ minecraft:air`),
        rcon(`execute at ${bot.username} if block ~ ~ ~ minecraft:air`),
        rcon(`execute at ${bot.username} if block ~ ~1 ~ minecraft:air`),
        rcon(`execute at ${bot.username} if block ~ ~2 ~ minecraft:air`),
      ]);
      if (checks.every((line) => passed(line))) {
        return { x, y, z };
      }
    }
    throw new Error("no clear air spot found for b268 platform");
  }

  async function clearPlatformArea() {
    if (platform) {
      await rcon(
        `fill ${platform.x1} ${platform.floorY} ${platform.z1} ${platform.x2} ${platform.y + 4} ${platform.z2} minecraft:air`
      );
      await rcon(
        `kill @e[type=minecraft:item,x=${platform.cx},y=${platform.y},z=${platform.cz},distance=..24]`
      );
      platform = null;
    }
    if (forceload) {
      await rcon(`forceload remove ${forceload.x1} ${forceload.z1} ${forceload.x2} ${forceload.z2}`);
      forceload = null;
    }
  }

  // ---- /lifeadmin helpers ----
  function parseLifeStatus(line) {
    const s = strip(line);
    if (!s.includes("lifeadmin status")) {
      throw new Error(`unexpected lifeadmin status output: ${s.slice(0, 300)}`);
    }
    const mainMatch = s.match(/main=([A-Za-z_,]+)/);
    const mainJobs = mainMatch && mainMatch[1] !== "none" ? mainMatch[1].split(",").filter(Boolean) : [];
    const jobs = {};
    for (const key of Object.keys(JOB)) {
      const m = s.match(new RegExp(`\\b${key} lv=(\\d+) xp=(\\d+)`));
      if (m) jobs[key] = { level: Number(m[1]), xp: Number(m[2]) };
    }
    return { raw: s, mainJobs, jobs };
  }

  async function lifeStatus(playerName) {
    return parseLifeStatus(await rcon(`lifeadmin status ${playerName}`));
  }

  async function setLevel(playerName, jobKey, level) {
    const out = await rcon(`lifeadmin setlevel ${playerName} ${jobKey} ${level}`);
    ctx.note(`setlevel ${playerName} ${jobKey} ${level}: ${out.slice(0, 160)}`);
    return until(
      `${playerName} ${jobKey} lv=${level}`,
      async () => {
        const st = await lifeStatus(playerName);
        const cur = st.jobs[jobKey];
        return cur && cur.level === level ? st : null;
      },
      20_000,
      300
    );
  }

  function expectedXp(base, isMain) {
    // xpCarryRem is 0 right after setlevel. Gained work XP: main +20% (12,000 bps),
    // non-main halved (5,000 bps, B-284). Coin/quest/rune are not involved here
    // (boss processing is JOB_XP only), so only this XP conversion changes.
    return isMain ? Math.floor((base * 12_000) / 10_000) : Math.floor((base * 5_000) / 10_000);
  }

  async function waitJobXpDelta(playerName, jobKey, baselineXp, expectedDelta, label) {
    return until(
      `${label} ${playerName} ${jobKey} +${expectedDelta}xp`,
      async () => {
        const st = await lifeStatus(playerName);
        const cur = st.jobs[jobKey];
        if (!cur) throw new Error(`status lacks ${jobKey}: ${st.raw}`);
        const delta = cur.xp - baselineXp;
        if (delta === expectedDelta) return st;
        if (delta > expectedDelta) {
          throw new Error(`${label}: ${jobKey} delta=${delta} exceeded expected=${expectedDelta} (baseline=${baselineXp} now=${cur.xp})`);
        }
        return null;
      },
      25_000,
      400
    );
  }

  // ---- DB boss-parent verification (JOB_XP only, no coin/quest/rune, no LIFE_PAY outbox) ----
  function bossBaselineKey(uuid, actionKey, jobId) {
    return `${uuid}|${actionKey}|${jobId}`;
  }

  function snapshotBossBaselines() {
    const combos = [
      [uuid1, "boss_refine", JOB.MINER],
      [uuid1, "boss_cook", JOB.HARVESTER_CHEF],
      [uuid1, "boss_brew", JOB.ALCHEMIST],
      [uuid2, "boss_tool", JOB.BLACKSMITH],
    ];
    for (const [uuid, actionKey, jobId] of combos) {
      const rows = lQuery(
        "SELECT canonical_parent_id FROM life_activity_parents WHERE player_uuid=? AND action_key=? AND job_id=?",
        [uuid, actionKey, jobId]
      );
      baselineBossParents.set(bossBaselineKey(uuid, actionKey, jobId), new Set(rows.map((r) => r.canonical_parent_id)));
    }
  }

  async function checkBossParent(uuid, actionKey, jobId, expectedGainedXp, label) {
    const baseline = baselineBossParents.get(bossBaselineKey(uuid, actionKey, jobId)) || new Set();
    const found = await until(
      `${label} boss parent in DB`,
      async () => {
        const rows = lQuery(
          "SELECT canonical_parent_id, count, main_bps, lv_start FROM life_activity_parents WHERE player_uuid=? AND action_key=? AND job_id=?",
          [uuid, actionKey, jobId]
        ).filter((r) => !baseline.has(r.canonical_parent_id));
        return rows.length === 1 ? rows[0] : null;
      },
      25_000,
      400
    );
    const canon = found.canonical_parent_id;
    const reservations = lQuery(
      "SELECT reward_branch, reserved_payout_minor, reserved_gained_xp, reserved_rune_xp, reserved_quest_items_json " +
        "FROM life_activity_branch_reservations WHERE canonical_parent_id=?",
      [canon]
    );
    if (reservations.length !== 1 || reservations[0].reward_branch !== "JOB_XP") {
      throw new Error(`${label}: boss parent reservations must be exactly [JOB_XP], got ${JSON.stringify(reservations)}`);
    }
    const res = reservations[0];
    const questJson = String(res.reserved_quest_items_json ?? "[]");
    if (
      Number(res.reserved_gained_xp) !== expectedGainedXp ||
      Number(res.reserved_payout_minor) !== 0 ||
      Number(res.reserved_rune_xp) !== 0 ||
      (questJson !== "[]" && questJson !== "")
    ) {
      throw new Error(
        `${label}: reservation mismatch gained=${res.reserved_gained_xp} expected=${expectedGainedXp} payout=${res.reserved_payout_minor} rune=${res.reserved_rune_xp} quest=${questJson}`
      );
    }
    const claims = lQuery(
      "SELECT reward_branch FROM life_activity_branch_claims WHERE canonical_parent_id=?",
      [canon]
    ).map((r) => r.reward_branch);
    if (claims.length !== 1 || claims[0] !== "JOB_XP") {
      throw new Error(`${label}: claims must be exactly [JOB_XP], got ${claims.join(",")}`);
    }
    const outbox = lQuery(
      "SELECT business_id FROM life_payout_outbox WHERE player_uuid=? AND source_event_id=?",
      [uuid, `${canon}:COIN_PAYOUT`]
    );
    if (outbox.length !== 0) {
      throw new Error(`${label}: LIFE_PAY outbox rows exist for boss parent: ${JSON.stringify(outbox)}`);
    }
    checkedBossParents.add(canon);
    ctx.note(
      `${label}: parent ok count=${found.count} main_bps=${found.main_bps} lv_start=${found.lv_start} gainedXp=${res.reserved_gained_xp}`
    );
    return canon;
  }

  // ---- crafting-table window helpers (b245b-life-slice3 pattern) ----
  const CRAFT_TOP = 10;

  function winSlots(bot) {
    return bot.currentWindow ? bot.currentWindow.slots : [];
  }

  function cursorStack(bot) {
    const win = bot.currentWindow;
    if (!win) return null;
    const cursor = win.selectedItem ?? win.cursorItem ?? win.clickedItem;
    return cursor && cursor.name && Number(cursor.count) > 0 ? cursor : null;
  }

  async function closeWindowSafe(bot) {
    if (!bot || !bot.currentWindow) return;
    try {
      bot.closeWindow(bot.currentWindow);
    } catch {
      // ignore
    }
    await until("window closed", () => !bot.currentWindow, 3_000, 100).catch(() => {});
  }

  function rawUseBlock(bot, blockPos) {
    const bp = bot.entity.position;
    const centerX = blockPos.x + 0.5;
    const centerZ = blockPos.z + 0.5;
    let direction;
    let cursorX = 0.5;
    let cursorY = 0.5;
    let cursorZ = 0.5;
    if (bp.y >= blockPos.y + 1) {
      direction = 1;
      cursorY = 1.0;
    } else if (Math.abs(bp.x - centerX) >= Math.abs(bp.z - centerZ)) {
      direction = bp.x < centerX ? 4 : 5;
      cursorX = direction === 4 ? 0.0 : 1.0;
    } else {
      direction = bp.z < centerZ ? 2 : 3;
      cursorZ = direction === 2 ? 0.0 : 1.0;
    }
    placeSeq += 1;
    bot._client.write("block_place", {
      hand: "main_hand",
      location: { x: blockPos.x, y: blockPos.y, z: blockPos.z },
      direction,
      cursorX,
      cursorY,
      cursorZ,
      insideBlock: false,
      worldBorderHit: false,
      sequence: placeSeq,
    });
  }

  async function waitCraftWindow(bot, timeoutMs) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      if (bot.currentWindow) return bot.currentWindow;
      await ctx.sleep(100);
    }
    return bot.currentWindow || null;
  }

  async function openCraftWindow(bot, tablePos, standPos) {
    bot.physicsEnabled = false;
    await rcon(`tp ${bot.username} ${standPos.x} ${standPos.y} ${standPos.z} 0 0`);
    await ctx.sleep(400);
    // B-251 central guard cancels right-click while holding a raw residue
    // (residue_id), so open the table with an empty hand before selecting grid items.
    try {
      await selectEmptyHotbarSlot(bot);
    } catch (err) {
      ctx.note(`openCraftWindow empty-hand fallback failed for ${bot.username}: ${err.message}`);
    }
    const block = await until(
      `crafting_table block visible to ${bot.username}`,
      () => {
        const b = bot.blockAt(vec(bot, tablePos.x, tablePos.y, tablePos.z));
        return b && b.name === "crafting_table" ? b : null;
      },
      8_000,
      150
    );
    let win = null;
    const attempts = [];
    for (let attempt = 1; attempt <= 3 && !win; attempt++) {
      if (bot.currentWindow) {
        await closeWindowSafe(bot);
        await ctx.sleep(300);
      }
      try {
        await bot.lookAt(vec(bot, tablePos.x + 0.5, tablePos.y + 0.5, tablePos.z + 0.5), true);
      } catch (err) {
        attempts.push(`a${attempt}:look=${err.message}`);
      }
      try {
        await bot.activateBlock(block);
      } catch (err) {
        attempts.push(`a${attempt}:activate=${err.message}`);
      }
      win = await waitCraftWindow(bot, 1_200);
      if (!win) {
        try {
          rawUseBlock(bot, tablePos);
        } catch (err) {
          attempts.push(`a${attempt}:raw=${err.message}`);
        }
        win = await waitCraftWindow(bot, 2_300);
      }
      if (win && win.slots.length < CRAFT_TOP) {
        ctx.note(`craft window undersized attempt=${attempt} type=${win.type} slots=${win.slots.length}`);
        await closeWindowSafe(bot);
        win = null;
      }
      if (!win) await ctx.sleep(300);
    }
    if (!win) {
      throw new Error(
        `crafting window did not open for ${bot.username} ` +
          `(table=${tablePos.x},${tablePos.y},${tablePos.z} botPos=${bot.entity.position} ` +
          `curWin=${bot.currentWindow ? bot.currentWindow.type : "none"} attempts=${attempts.join(" | ") || "no-errors"})`
      );
    }
    if (win.slots.length !== 46) {
      throw new Error(`unexpected crafting window slots=${win.slots.length} type=${win.type} (expected 46)`);
    }
    return win;
  }

  async function craftPickUp(bot, itemName) {
    const slots = winSlots(bot);
    let idx = -1;
    for (let i = CRAFT_TOP; i < slots.length; i += 1) {
      if (slots[i] && slots[i].name === itemName) {
        idx = i;
        break;
      }
    }
    if (idx < 0) throw new Error(`craft: ${itemName} not found in player slots of ${bot.username}`);
    await bot.clickWindow(idx, 0, 0);
    await ctx.sleep(200);
    const cur = cursorStack(bot);
    if (!cur || cur.name !== itemName) {
      throw new Error(`craft: picking up ${itemName} left cursor=${cur ? cur.name : "none"}`);
    }
    return cur;
  }

  async function craftRightPlaceOne(bot, gridSlot) {
    await bot.clickWindow(gridSlot, 1, 0);
    await ctx.sleep(200);
  }

  async function craftReturnCursor(bot) {
    if (!cursorStack(bot)) return;
    const slots = winSlots(bot);
    let emptyIdx = -1;
    for (let i = CRAFT_TOP; i < slots.length; i += 1) {
      if (!slots[i]) {
        emptyIdx = i;
        break;
      }
    }
    if (emptyIdx < 0) throw new Error("craft: no empty player slot to return cursor stack");
    await bot.clickWindow(emptyIdx, 0, 0);
    await ctx.sleep(200);
  }

  async function placeTwoIntoGrid(bot, firstName, secondName) {
    await craftPickUp(bot, firstName);
    await craftRightPlaceOne(bot, 1);
    await craftReturnCursor(bot);
    await craftPickUp(bot, secondName);
    await craftRightPlaceOne(bot, 2);
    await craftReturnCursor(bot);
    if (cursorStack(bot)) {
      throw new Error(`craft grid placement left cursor=${cursorStack(bot).name}`);
    }
  }

  // ---- cooking station helpers (b185 pattern) ----
  async function placeStationAt(bot, utensilId, sx, sy, sz) {
    await rcon(`cook admin giveutensil ${bot.username} ${utensilId} 1`);
    await equipItem(bot, "paper");
    await tpBot(bot, sx - 1.3, sy + 1, sz + 0.5);
    await bot.lookAt(vec(bot, sx + 0.5, sy + 1.2, sz + 0.5), true);
    const mark = markMessages(bot);
    await sneakOn(bot);
    writeBlockPlace(bot, sx, sy, sz, 1, 1.0);
    await waitMessageSince(bot, mark, (l) => l.includes("を設置しました！"), `station ${utensilId} placed`, 8_000);
    await sneakOff(bot);
    await ctx.sleep(200);
  }

  async function recoverStationAt(bot, sx, sy, sz, utensilId) {
    await rcon(`clear ${bot.username}`);
    await ctx.sleep(200);
    await tpBot(bot, sx + 1.5, sy + 1, sz + 0.5);
    await bot.lookAt(vec(bot, sx + 0.5, sy + 1.1, sz + 0.5), true);
    const entity = await findInteractionNear(bot, sx + 0.5, sy + 1, sz + 0.5);
    const mark = markMessages(bot);
    await sneakOn(bot);
    bot.attack(entity);
    await waitMessageSince(bot, mark, (l) => l.includes("と未使用素材を回収しました"), `station ${utensilId} recovered`, 8_000);
    await sneakOff(bot);
    await ctx.sleep(200);
  }

  // ---- 3D alchemy furnace helpers (b187 pattern) ----
  async function rightClickBlock(bot, x, y, z, cursorY = 0.8) {
    const target = vec(bot, x, y, z);
    await bot.lookAt(target.offset(0.5, cursorY, 0.5), true);
    await ctx.sleep(250);
    placeSeq += 1;
    bot._client.write("block_place", {
      hand: "main_hand",
      location: target,
      direction: 1,
      cursorX: 0.5,
      cursorY,
      cursorZ: 0.5,
      insideBlock: false,
      worldBorderHit: false,
      sequence: placeSeq,
    });
  }

  async function countBoxEntities(type, x, y, z, dx = 3, dy = 4, dz = 3) {
    const raw = await rcon(
      `execute if entity @e[type=minecraft:${type},x=${x},y=${y},z=${z},dx=${dx},dy=${dy},dz=${dz}]`
    );
    return parseEntityCount(raw);
  }

  async function countFurnaceEntities(x, y, z) {
    const items = await countBoxEntities("item_display", x - 1, y - 1, z - 1, 4, 4, 4);
    const texts = await countBoxEntities("text_display", x - 1, y - 1, z - 1, 4, 4, 4);
    const inters = await countBoxEntities("interaction", x - 1, y - 1, z - 1, 4, 4, 4);
    return { items, texts, inters, total: items + texts + inters };
  }

  function findFurnaceInteraction(bot, x, y, z) {
    return (
      Object.values(bot.entities).find(
        (e) =>
          e &&
          e.name === "interaction" &&
          Math.abs(e.position.x - (x + 1)) <= 2.5 &&
          Math.abs(e.position.y - y) <= 2.5 &&
          Math.abs(e.position.z - (z + 1)) <= 2.5
      ) || null
    );
  }

  async function rightClickFurnace(bot, x, y, z) {
    const inter = findFurnaceInteraction(bot, x, y, z);
    const aim = vec(bot, x + 1.0, y + 0.8, z + 1.0);
    await bot.lookAt(aim, true).catch(() => {});
    await ctx.sleep(200);
    if (inter) {
      bot._client.write("use_entity", {
        target: inter.id,
        hand: "main_hand",
        location: { x: 0, y: 0.6, z: 0 },
        sneaking: false,
      });
      return true;
    }
    await rightClickBlock(bot, x, y, z, 0.8);
    return false;
  }

  async function shiftLeftClickFurnace(bot, x, y, z, forceBlockDig = false) {
    const inter = findFurnaceInteraction(bot, x, y, z);
    const aim = vec(bot, x + 1.0, y + 0.8, z + 1.0);
    await bot.lookAt(aim, true).catch(() => {});
    const prevPhysics = bot.physicsEnabled;
    bot.physicsEnabled = true;
    bot.setControlState("sneak", true);
    await ctx.sleep(350);
    try {
      if (inter && !forceBlockDig) {
        bot._client.write("attack", { entityId: inter.id });
      } else {
        digSeq += 1;
        bot._client.write("block_dig", {
          status: 0,
          location: { x, y, z },
          face: 1,
          sequence: digSeq,
        });
      }
      await ctx.sleep(250);
    } finally {
      bot.setControlState("sneak", false);
      bot.physicsEnabled = prevPhysics;
    }
  }

  async function removeFurnace(bot, ax, ay, az, footprint) {
    // Empty-pot removal: 2x Shift+Left (ingredient return first if the pot is not empty).
    for (let attempt = 0; attempt < 3; attempt += 1) {
      await shiftLeftClickFurnace(bot, ax, ay, az, false);
      await ctx.sleep(450);
      const gone = await Promise.all(
        footprint.map(([bx, by, bz]) => rcon(`execute if block ${bx} ${by} ${bz} minecraft:air`))
      );
      if (gone.every((line) => passed(line))) break;
      if (attempt === 2) {
        await shiftLeftClickFurnace(bot, ax, ay, az, true);
        await ctx.sleep(400);
        await shiftLeftClickFurnace(bot, ax, ay, az, true);
        await ctx.sleep(400);
      }
    }
    await until(
      "furnace footprint restored to air",
      async () => {
        const checks = await Promise.all(
          footprint.map(([bx, by, bz]) => rcon(`execute if block ${bx} ${by} ${bz} minecraft:air`))
        );
        return checks.every((line) => passed(line));
      },
      6_000,
      200
    );
    const left = await countFurnaceEntities(ax, ay, az);
    if (left.total !== 0) {
      throw new Error(`furnace entities remained after removal: items=${left.items} texts=${left.texts} inters=${left.inters}`);
    }
    furnacePlaced = false;
  }

  try {
    await ctx.step("1. ゲートON確認・2ボット参加・隔離プラットフォーム準備", async () => {
      const statusLine = await rcon("cook admin status");
      ctx.note(`cook admin status: ${statusLine}`);
      if (!/dishes=44(?!\d)/.test(statusLine)) {
        throw new Error(`gate ON expected dishes=44 in cook admin status: ${statusLine.slice(0, 400)}`);
      }
      if (!/db=ok/.test(statusLine)) {
        throw new Error(`cook admin status db must be ok: ${statusLine.slice(0, 400)}`);
      }

      bots[BOT1] = await ctx.bots.join(BOT1, 90_000);
      bots[BOT2] = await ctx.bots.join(BOT2, 90_000);
      for (const name of [BOT1, BOT2]) {
        bots[name].physicsEnabled = false;
        attachMessageLog(bots[name]);
        await rcon(`gamemode survival ${name}`);
        await rcon(`effect clear ${name}`);
        await rcon(`clear ${name}`);
      }

      // FuguLife SPI is live (registered on enable): a status read must parse.
      const probe = await lifeStatus(BOT1);
      ctx.note(`lifeadmin probe: ${probe.raw.slice(0, 220)}`);
      for (const key of Object.keys(JOB)) {
        if (!probe.jobs[key]) throw new Error(`lifeadmin status missing job ${key}: ${probe.raw}`);
      }

      await rcon("cook admin clearfeasts");
      await rcon("cook admin clearcrops");
      await rcon("cook admin clearskillets");
      await rcon("cook admin clearstations");

      const spot = await findFreePlatformSpot(bots[BOT1]);
      forceload = { x1: spot.x - 16, z1: spot.z - 16, x2: spot.x + 16, z2: spot.z + 16 };
      await rcon(`forceload add ${forceload.x1} ${forceload.z1} ${forceload.x2} ${forceload.z2}`);
      platform = {
        cx: spot.x,
        y: spot.y,
        floorY: spot.y - 1,
        cz: spot.z,
        x1: spot.x - 5,
        z1: spot.z - 5,
        x2: spot.x + 5,
        z2: spot.z + 5,
      };
      await rcon(
        `fill ${platform.x1} ${platform.floorY} ${platform.z1} ${platform.x2} ${platform.floorY} ${platform.z2} minecraft:stone`
      );
      await rcon(
        `setblock ${platform.cx + 3} ${platform.y} ${platform.cz} minecraft:crafting_table`
      );
      await tpBot(bots[BOT1], platform.cx + 0.5, platform.y, platform.cz + 0.5);
      await tpBot(bots[BOT2], platform.cx + 2.5, platform.y, platform.cz + 0.5);

      snapshotBossBaselines();
      baselineLifeXp = lifeXpValues();
      ctx.note(`baseline players.yml life-xp entries=${baselineLifeXp.length}`);
      return `dishes=44 db=ok platform=(${platform.cx},${platform.y},${platform.cz}) lifeadmin=ok`;
    }, 180_000);

    await ctx.step("2. ゲートON時の管理付与（ボス料理/王殺し霊薬）", async () => {
      const bot = bots[BOT1];
      await rcon(`clear ${BOT1}`);
      await ctx.sleep(200);
      const cookGive = await rcon(`cook admin give ${BOT1} boss_ignis_grill`);
      ctx.note(`cook admin give boss_ignis_grill: ${cookGive.slice(0, 240)}`);
      if (!cookGive.includes("付与しました")) {
        throw new Error(`gate ON cook admin give must succeed: ${cookGive.slice(0, 400)}`);
      }
      const ignis = await inventoryHasPdc(bot, PDC_DISH, "boss_ignis_grill");
      if (!ignis.found) {
        throw new Error(`boss_ignis_grill dish_id PDC missing after admin give: ${ignis.last.slice(0, 500)}`);
      }

      await rcon(`clear ${BOT1}`);
      await ctx.sleep(200);
      const potionGive = await rcon(`fugupotion give ${BOT1} boss_slayer_guard`);
      ctx.note(`fugupotion give boss_slayer_guard: ${potionGive.slice(0, 240)}`);
      if (!potionGive.includes("を渡しました")) {
        throw new Error(`gate ON fugupotion give must succeed: ${potionGive.slice(0, 400)}`);
      }
      const guard = await inventoryHasPdc(bot, PDC_POTION_KIND, "boss_slayer_guard");
      if (!guard.found) {
        throw new Error(`boss_slayer_guard kind PDC missing after admin give: ${guard.last.slice(0, 500)}`);
      }
      await rcon(`clear ${BOT1}`);
      return "dishes=44 gate ON: boss dish + boss potion admin give both succeeded with PDC";
    }, 120_000);

    await ctx.step("3. 精錬（生残滓+石炭→精錬残滓・通常素材拒否・MINER XP+8（ベース））", async () => {
      const bot = bots[BOT1];
      const tablePos = { x: platform.cx + 3, y: platform.y, z: platform.cz };
      const standPos = { x: tablePos.x + 0.5, y: platform.y, z: tablePos.z + 1.5 };
      const st0 = await setLevel(BOT1, "MINER", 1);
      const baseXp = st0.jobs.MINER.xp;
      const expected = expectedXp(8, st0.mainJobs.includes("MINER"));

      // Negative control: plain amethyst_shard + coal must yield no result.
      await rcon(`clear ${BOT1}`);
      await rcon(`give ${BOT1} minecraft:amethyst_shard 1`);
      await rcon(`give ${BOT1} minecraft:coal 1`);
      await until("plain amethyst+coal in inventory", () => totalInventoryCount(bot) >= 2, 6_000, 120);
      await openCraftWindow(bot, tablePos, standPos);
      await placeTwoIntoGrid(bot, "amethyst_shard", "coal");
      await ctx.sleep(900);
      const negResult = winSlots(bot)[0];
      await closeWindowSafe(bot);
      await ctx.sleep(300);
      if (negResult) {
        throw new Error(`plain amethyst+coal unexpectedly produced a result: ${negResult.name}`);
      }
      const negPdc = await inventoryHasPdc(bot, PDC_REFINED, "chogath_refined");
      if (negPdc.found) {
        throw new Error(`plain materials unexpectedly produced refined residue: ${negPdc.last.slice(0, 300)}`);
      }

      // Positive: real residue (PDC) + coal via the crafting table.
      await rcon(`clear ${BOT1}`);
      await ctx.sleep(200);
      const giveOut = await rcon(`lifeadmin giveboss ${BOT1} chogath raw 1`);
      if (!giveOut.includes("付与しました")) {
        throw new Error(`lifeadmin giveboss raw failed: ${giveOut.slice(0, 300)}`);
      }
      await rcon(`give ${BOT1} minecraft:coal 1`);
      await until("raw residue+coal in inventory", () => totalInventoryCount(bot) >= 2, 6_000, 120);
      await openCraftWindow(bot, tablePos, standPos);
      await placeTwoIntoGrid(bot, "amethyst_shard", "coal");
      await until(
        "refined result in crafting result slot",
        () => {
          const it = winSlots(bot)[0];
          return it && it.name === "amethyst_shard" ? it : null;
        },
        5_000,
        150
      );
      await bot.clickWindow(0, 0, 1); // shift-click take-out (CraftItemEvent route)
      await ctx.sleep(500);
      await closeWindowSafe(bot);
      await ctx.sleep(400);
      const refined = await inventoryHasPdc(bot, PDC_REFINED, "chogath_refined");
      if (!refined.found) {
        throw new Error(`refined residue PDC missing after crafting: ${refined.last.slice(0, 500)}`);
      }
      await waitJobXpDelta(BOT1, "MINER", baseXp, expected, "boss_refine");
      await checkBossParent(uuid1, "boss_refine", JOB.MINER, expected, "boss_refine");
      return `plain rejected; raw chogath + coal -> chogath_refined ok; MINER +${expected}xp`;
    }, 180_000);

    await ctx.step("4. ボス料理（氷結の冷製スープ: Lv9拒否/Lv10調理成功・CHEF XP+40（ベース））", async () => {
      const bot = bots[BOT1];
      const caulX = platform.cx + 1;
      const caulY = platform.y + 1;
      const caulZ = platform.cz;
      await rcon(`setblock ${caulX} ${platform.y} ${caulZ} minecraft:campfire[lit=true]`);
      await rcon(`setblock ${caulX} ${caulY} ${caulZ} minecraft:water_cauldron[level=3]`);
      await waitBlock(bot, caulX, caulY, caulZ, "water_cauldron");
      await tpBot(bot, caulX - 1.3, platform.y, caulZ + 0.5);
      await bot.lookAt(vec(bot, caulX + 0.5, caulY + 0.8, caulZ + 0.5), true);

      const insertIntoCauldron = async (label) => {
        const mark = markMessages(bot);
        writeBlockPlace(bot, caulX, caulY, caulZ, 1, 1.0);
        return mark;
      };

      // Lv9: refined residue insert must be rejected without consumption.
      const st9 = await setLevel(BOT1, "HARVESTER_CHEF", 9);
      void st9;
      await rcon(`clear ${BOT1}`);
      await ctx.sleep(200);
      await rcon(`lifeadmin giveboss ${BOT1} glacies_mech refined 1`);
      await equipCustomByPdc(bot, PDC_REFINED, "glacies_mech_refined", "精錬・氷結の残滓", "Lv9 refined equip");
      const rejMark = await insertIntoCauldron("glacies refined Lv9");
      const rejLine = await waitMessageSince(
        bot,
        rejMark,
        (l) => l.includes("農林料理師 Lv10 で解禁"),
        "glacies refined Lv9 locked warning",
        8_000
      );
      await ctx.sleep(400);
      if (countItem(bot, "blue_ice") !== 1) {
        throw new Error(`Lv9 refined residue was consumed despite lock: blue_ice=${countItem(bot, "blue_ice")} rej=[${rejLine}]`);
      }
      if (messagesSince(bot, rejMark).some((l) => l.includes("投入:"))) {
        throw new Error(`Lv9 refined insert reported success: ${messagesSince(bot, rejMark).join(" | ")}`);
      }

      // Lv10: insert refined + tomato + onion + herb, then cook.
      const st10 = await setLevel(BOT1, "HARVESTER_CHEF", 10);
      const baseXp = st10.jobs.HARVESTER_CHEF.xp;
      const expected = expectedXp(40, st10.mainJobs.includes("HARVESTER_CHEF"));
      const okMark = await insertIntoCauldron("glacies refined Lv10");
      await waitMessageSince(bot, okMark, (l) => l.includes("投入:"), "glacies refined inserted Lv10", 8_000);
      await ctx.sleep(150);
      if (countItem(bot, "blue_ice") !== 0) {
        throw new Error(`Lv10 refined residue was not consumed on insert: blue_ice=${countItem(bot, "blue_ice")}`);
      }
      const addIngredient = async (ingId, display, materialNeedle) => {
        await rcon(`cook admin giveing ${BOT1} ${ingId} 1`);
        await until(`${ingId} in inventory`, () => totalInventoryCount(bot) >= 1, 6_000, 120);
        await equipCustomByPdc(bot, PDC_INGREDIENT, ingId, display, `equip ${ingId}`);
        void materialNeedle;
        const m = markMessages(bot);
        writeBlockPlace(bot, caulX, caulY, caulZ, 1, 1.0);
        await waitMessageSince(bot, m, (l) => l.includes("投入:"), `${ingId} inserted`, 8_000);
        await ctx.sleep(150);
      };
      await addIngredient("tomato", "トマト");
      await addIngredient("onion", "たまねぎ");
      await addIngredient("herb", "香りハーブ");

      await selectEmptyHotbarSlot(bot);
      const cookMark = markMessages(bot);
      writeBlockPlace(bot, caulX, caulY, caulZ, 1, 1.0);
      // Completion may arrive directly (auto mode) or after the heat-bar minigame clicks.
      const done = await until(
        "boss_glacies_soup completion started",
        async () => {
          const lines = messagesSince(bot, cookMark);
          if (lines.some((l) => l.includes("氷結の冷製スープ") || l.includes("完成"))) return "direct";
          if (lines.some((l) => l.includes("火加減"))) return "minigame";
          const pdc = await inventoryHasPdc(bot, PDC_DISH, "boss_glacies_soup");
          return pdc.found ? "pdc-direct" : null;
        },
        10_000,
        300
      );
      if (done === "minigame") {
        await ctx.sleep(350);
        writeBlockPlace(bot, caulX, caulY, caulZ, 1, 1.0);
        await ctx.sleep(450);
        writeBlockPlace(bot, caulX, caulY, caulZ, 1, 1.0);
      }
      await until(
        "boss_glacies_soup dish_id PDC in inventory",
        async () => {
          const pdc = await inventoryHasPdc(bot, PDC_DISH, "boss_glacies_soup");
          return pdc.found ? pdc : null;
        },
        15_000,
        400
      );
      await waitJobXpDelta(BOT1, "HARVESTER_CHEF", baseXp, expected, "boss_cook");
      await checkBossParent(uuid1, "boss_cook", JOB.HARVESTER_CHEF, expected, "boss_cook");
      // Clean the cauldron blocks for later steps.
      await rcon(`setblock ${caulX} ${caulY} ${caulZ} minecraft:air`);
      await rcon(`setblock ${caulX} ${platform.y} ${caulZ} minecraft:air`);
      return `Lv9 reject=[${rejLine.slice(0, 120)}]; Lv10 cook ok; CHEF +${expected}xp`;
    }, 240_000);

    await ctx.step("5. 上位ボス料理ゲート（灰燼の精錬残滓: Lv29拒否/Lv30投入許可）", async () => {
      const bot = bots[BOT1];
      const sx = platform.cx - 2;
      const sy = platform.floorY;
      const sz = platform.cz + 2;
      await rcon(`clear ${BOT1}`);
      await ctx.sleep(200);
      await placeStationAt(bot, "stone_oven", sx, sy, sz);
      await setLevel(BOT1, "HARVESTER_CHEF", 29);
      await rcon(`lifeadmin giveboss ${BOT1} ashvald refined 1`);
      await equipCustomByPdc(bot, PDC_REFINED, "ashvald_refined", "精錬・灰燼の残滓", "Lv29 ashvald refined equip");
      await tpBot(bot, sx - 1.3, sy + 1, sz + 0.5);
      await bot.lookAt(vec(bot, sx + 0.5, sy + 1.2, sz + 0.5), true);
      const rejMark = markMessages(bot);
      writeBlockPlace(bot, sx, sy, sz, 1, 1.0);
      const rejLine = await waitMessageSince(
        bot,
        rejMark,
        (l) => l.includes("農林料理師 Lv30 で解禁"),
        "ashvald refined Lv29 locked warning",
        8_000
      );
      await ctx.sleep(400);
      if (countItem(bot, "netherite_scrap") !== 1) {
        throw new Error(`Lv29 ashvald refined was consumed despite lock: netherite_scrap=${countItem(bot, "netherite_scrap")}`);
      }
      if (messagesSince(bot, rejMark).some((l) => l.includes("投入:"))) {
        throw new Error(`Lv29 ashvald insert reported success: ${messagesSince(bot, rejMark).join(" | ")}`);
      }

      const st30 = await setLevel(BOT1, "HARVESTER_CHEF", 30);
      const baseXp = st30.jobs.HARVESTER_CHEF.xp;
      const okMark = markMessages(bot);
      writeBlockPlace(bot, sx, sy, sz, 1, 1.0);
      await waitMessageSince(bot, okMark, (l) => l.includes("投入:"), "ashvald refined inserted Lv30", 8_000);
      await ctx.sleep(300);
      if (countItem(bot, "netherite_scrap") !== 0) {
        throw new Error(`Lv30 ashvald refined was not consumed on insert: netherite_scrap=${countItem(bot, "netherite_scrap")}`);
      }
      const afterInsert = await lifeStatus(BOT1);
      if (afterInsert.jobs.HARVESTER_CHEF.xp !== baseXp) {
        throw new Error(`insert alone must not grant XP: before=${baseXp} after=${afterInsert.jobs.HARVESTER_CHEF.xp}`);
      }
      await recoverStationAt(bot, sx, sy, sz, "stone_oven");
      const recovered = await inventoryHasPdc(bot, PDC_REFINED, "ashvald_refined");
      if (!recovered.found) {
        ctx.note(`note: station recovery did not return ashvald refined visibly (${recovered.last.slice(0, 200)})`);
      }
      await rcon(`clear ${BOT1}`);
      return `Lv29 reject=[${rejLine.slice(0, 120)}]; Lv30 insert accepted; station recovered`;
    }, 240_000);

    await ctx.step("6. 王殺し霊薬（錬金炉: Lv9/10/29/30・醸造成功・ALCHEMIST XP+55（ベース））", async () => {
      const bot = bots[BOT1];
      // Normalize auto-stir (b187 pattern): the furnace brew must complete deterministically.
      const overview = await playerCommand(
        bot,
        "/alchemy",
        (t) => t.includes("かき混ぜミニゲーム:"),
        "alchemy overview minigame state",
        15_000
      );
      if (overview.includes("かき混ぜミニゲーム: ON")) {
        await playerCommand(
          bot,
          "/alchemy toggle minigame",
          (t) => t.includes("かき混ぜミニゲームを OFF（自動攪拌）にしました"),
          "alchemy minigame OFF",
          15_000
        );
        autoStirChanged = true;
      } else if (!overview.includes("かき混ぜミニゲーム: OFF")) {
        await playerCommand(bot, "/alchemy toggle minigame", (t) => t.includes("かき混ぜミニゲームを ON にしました"), "alchemy minigame ON cycle", 15_000);
        await playerCommand(
          bot,
          "/alchemy toggle minigame",
          (t) => t.includes("かき混ぜミニゲームを OFF（自動攪拌）にしました"),
          "alchemy minigame OFF cycle",
          15_000
        );
        autoStirChanged = true;
      }
      ctx.note(`auto-stir normalized (changed=${autoStirChanged}): ${overview.slice(0, 120)}`);

      const ax = platform.cx - 3;
      const ay = platform.y;
      const az = platform.cz;
      const footprint = [
        [ax, ay, az],
        [ax + 1, ay, az],
        [ax, ay, az + 1],
        [ax + 1, ay, az + 1],
      ];
      furnacePos = { ax, ay, az, footprint };

      await rcon(`clear ${BOT1}`);
      await ctx.sleep(200);
      const giveMsgP = ctx.bots.waitMessage(bot, (t) => /禁断の錬金.*×1/.test(strip(t)), 8_000).catch(() => null);
      await rcon(`fugupotion givecauldron ${BOT1} 1`);
      await giveMsgP;
      await equipItem(bot, "cauldron");
      await rcon(`tp ${BOT1} ${ax + 0.5} ${ay} ${az + 3.0} 180 35`);
      await ctx.sleep(400);
      await rightClickBlock(bot, ax, platform.floorY, az, 1.0);
      await until(
        "furnace BARRIER footprint placed (normal world)",
        async () => {
          if (countItem(bot, "cauldron") !== 0) return false;
          const checks = await Promise.all(
            footprint.map(([bx, by, bz]) => rcon(`execute if block ${bx} ${by} ${bz} minecraft:barrier`))
          );
          return checks.every((line) => passed(line));
        },
        8_000,
        200
      );
      const baseCounts = await until(
        "furnace displays spawned",
        async () => {
          const c = await countFurnaceEntities(ax, ay, az);
          return c.items >= 3 && c.inters >= 1 ? c : null;
        },
        8_000,
        200
      );
      furnacePlaced = true;
      ctx.note(`furnace placed: items=${baseCounts.items} inters=${baseCounts.inters}`);

      const insertRefined = async () => {
        await rightClickFurnace(bot, ax, ay, az);
      };
      const insertMaterial = async (itemName) => {
        await equipItem(bot, itemName);
        await rightClickFurnace(bot, ax, ay, az);
        try {
          await until(`${itemName} absorbed`, () => countItem(bot, itemName) === 0, 2_500, 150);
        } catch {
          if (countItem(bot, itemName) > 0) {
            await equipItem(bot, itemName);
            await rightClickBlock(bot, ax, ay, az, 0.8);
          }
          await until(`${itemName} absorbed (fallback)`, () => countItem(bot, itemName) === 0, 4_500, 150);
        }
      };

      await rcon(`tp ${BOT1} ${ax + 0.69} ${ay} ${az + 2.25} 180 15`);
      await ctx.sleep(300);

      // Lv9: basic refined insert rejected, not consumed.
      await setLevel(BOT1, "ALCHEMIST", 9);
      await rcon(`lifeadmin giveboss ${BOT1} chogath refined 1`);
      await equipCustomByPdc(bot, PDC_REFINED, "chogath_refined", "精錬・虚無の残滓", "Lv9 chogath refined equip");
      const before9 = await countFurnaceEntities(ax, ay, az);
      const rej9Mark = markMessages(bot);
      await insertRefined();
      const rej9 = await waitMessageSince(
        bot,
        rej9Mark,
        (l) => l.includes("錬金術師 Lv10 で解禁"),
        "chogath refined Lv9 locked warning",
        8_000
      );
      await ctx.sleep(400);
      if (countItem(bot, "amethyst_shard") !== 1) {
        throw new Error(`Lv9 refined insert consumed the item: amethyst_shard=${countItem(bot, "amethyst_shard")} rej=[${rej9}]`);
      }
      const after9 = await countFurnaceEntities(ax, ay, az);
      if (after9.items !== before9.items) {
        throw new Error(`Lv9 rejected insert changed furnace displays: before=${before9.items} after=${after9.items}`);
      }

      // Lv10: insert accepted, then base bottle + nether wart, auto-stir brew completes.
      const st10 = await setLevel(BOT1, "ALCHEMIST", 10);
      const baseXp = st10.jobs.ALCHEMIST.xp;
      const expected = expectedXp(55, st10.mainJobs.includes("ALCHEMIST"));
      const accMark = markMessages(bot);
      await insertRefined();
      await until(
        "chogath refined absorbed at Lv10",
        async () => {
          if (countItem(bot, "amethyst_shard") !== 0) return false;
          const c = await countFurnaceEntities(ax, ay, az);
          return c.items >= before9.items + 1;
        },
        6_000,
        200
      );
      void accMark;
      await rcon(`give ${BOT1} minecraft:potion[potion_contents={potion:"minecraft:water"}] 1`);
      await insertMaterial("potion");
      await rcon(`give ${BOT1} minecraft:nether_wart 1`);
      await insertMaterial("nether_wart");

      await rcon(`give ${BOT1} minecraft:stick 1`);
      await equipItem(bot, "stick");
      const brewMark = markMessages(bot);
      await rightClickFurnace(bot, ax, ay, az);
      try {
        await waitItem(bot, "potion", 1, 4_000);
      } catch {
        await equipItem(bot, "stick");
        await rightClickBlock(bot, ax, ay, az, 0.8);
        await waitItem(bot, "potion", 1, 6_000);
      }
      const brewLine = messagesSince(bot, brewMark).find((l) => l.includes("錬成完了")) || "(no completion line captured)";
      ctx.note(`brew completion line: ${brewLine}`);
      const guard = await inventoryHasPdc(bot, PDC_POTION_KIND, "boss_slayer_guard");
      if (!guard.found) {
        throw new Error(`boss_slayer_guard kind PDC missing after brew: ${guard.last.slice(0, 500)}`);
      }
      await waitJobXpDelta(BOT1, "ALCHEMIST", baseXp, expected, "boss_brew");
      await checkBossParent(uuid1, "boss_brew", JOB.ALCHEMIST, expected, "boss_brew");

      // Lv29: abyss refined rejected; Lv30: accepted. Then return it and remove the furnace.
      await rcon(`clear ${BOT1}`);
      await ctx.sleep(200);
      await setLevel(BOT1, "ALCHEMIST", 29);
      await rcon(`lifeadmin giveboss ${BOT1} void_sovereign refined 1`);
      await equipCustomByPdc(bot, PDC_REFINED, "void_sovereign_refined", "精錬・虚核の残滓", "Lv29 void refined equip");
      const rej29Mark = markMessages(bot);
      await insertRefined();
      const rej29 = await waitMessageSince(
        bot,
        rej29Mark,
        (l) => l.includes("錬金術師 Lv30 で解禁"),
        "void refined Lv29 locked warning",
        8_000
      );
      await ctx.sleep(400);
      if (countItem(bot, "ender_eye") !== 1) {
        throw new Error(`Lv29 void refined consumed despite lock: ender_eye=${countItem(bot, "ender_eye")} rej=[${rej29}]`);
      }
      await setLevel(BOT1, "ALCHEMIST", 30);
      const before30 = await countFurnaceEntities(ax, ay, az);
      await insertRefined();
      await until(
        "void refined absorbed at Lv30",
        async () => {
          if (countItem(bot, "ender_eye") !== 0) return false;
          const c = await countFurnaceEntities(ax, ay, az);
          return c.items >= before30.items + 1;
        },
        6_000,
        200
      );

      // Return the ingredient (Shift+Left) and remove the furnace.
      await rcon(`tp ${BOT1} ${ax + 0.5} ${ay} ${az + 2.4} 180 20`);
      await ctx.sleep(300);
      await shiftLeftClickFurnace(bot, ax, ay, az, false);
      try {
        await until(
          "void refined refunded via Shift+Left",
          async () => {
            const c = await countFurnaceEntities(ax, ay, az);
            return countItem(bot, "ender_eye") >= 1 && c.items === baseCounts.items;
          },
          3_000,
          200
        );
      } catch {
        await shiftLeftClickFurnace(bot, ax, ay, az, true);
        await until(
          "void refined refunded via Shift+Left fallback",
          () => countItem(bot, "ender_eye") >= 1,
          3_000,
          200
        );
      }
      await removeFurnace(bot, ax, ay, az, footprint);
      return `Lv9 reject + Lv10 brew (guard) + Lv29 reject + Lv30 accept; ALCHEMIST +${expected}xp; furnace removed`;
    }, 300_000);

    await ctx.step("7. D021: fugu_hunt_arena での錬金炉設置拒否", async () => {
      const bot = bots[BOT1];
      await rcon(`clear ${BOT1}`);
      await ctx.sleep(200);
      await rcon(`fugupotion givecauldron ${BOT1} 1`);
      await equipItem(bot, "cauldron");
      arenaTouched = true;
      // Ensure the colosseum world exists before addressing it with /execute in.
      const arenaPrep = await rcon("hunt arena colosseum");
      ctx.note(`arena world prep: ${arenaPrep.slice(0, 160)}`);
      if (!arenaPrep.includes("専用コロシアム")) {
        throw new Error(`colosseum world prep failed: ${arenaPrep.slice(0, 240)}`);
      }
      // Sky spot (y=80) so the colosseum floor itself is never modified.
      // Force-load the distant chunks; /fill and /setblock do not create unloaded chunks.
      const flReply = await rcon("execute in fugu_hunt_arena run forceload add 30 30 33 33");
      const fillFloor = await rcon("execute in fugu_hunt_arena run fill 30 80 30 33 80 33 minecraft:stone");
      await rcon("execute in fugu_hunt_arena run fill 30 81 30 33 83 33 minecraft:air");
      const tpReply = await rcon(`execute in fugu_hunt_arena run tp ${BOT1} 31.5 81 33.5 180 35`);
      let lastSet = "";
      const arenaBlock = await until(
        "arena support block present server-side",
        async () => {
          const probe = await rcon("execute in fugu_hunt_arena if block 31 80 31 minecraft:stone");
          if (passed(probe)) return probe;
          lastSet = await rcon("execute in fugu_hunt_arena run setblock 31 80 31 minecraft:stone");
          const probe2 = await rcon("execute in fugu_hunt_arena if block 31 80 31 minecraft:stone");
          return passed(probe2) ? probe2 : null;
        },
        10_000,
        400
      );
      ctx.note(
        `arena forceload=${flReply.slice(0, 80)} fill=${fillFloor.slice(0, 80)} set=${lastSet.slice(0, 80)} ` +
          `tp=${tpReply.slice(0, 100)} block=${arenaBlock.slice(0, 80)}`
      );
      await ctx.sleep(1_200);
      await equipItem(bot, "cauldron");
      const mark = markMessages(bot);
      await rightClickBlock(bot, 31, 80, 31, 1.0);
      const rej = await waitMessageSince(
        bot,
        mark,
        (l) => l.includes("ハントコロシアムでは禁断の錬金炉を設置できません"),
        "D021 arena placement rejection",
        10_000
      );
      await ctx.sleep(500);
      if (countItem(bot, "cauldron") !== 1) {
        throw new Error(`arena placement consumed the furnace item despite rejection: cauldron=${countItem(bot, "cauldron")}`);
      }
      const barrierCheck = await rcon("execute in fugu_hunt_arena if block 31 81 31 minecraft:barrier");
      if (passed(barrierCheck)) {
        throw new Error(`arena placement unexpectedly wrote BARRIER blocks: ${barrierCheck}`);
      }
      await rcon("execute in fugu_hunt_arena run fill 30 80 30 33 83 33 minecraft:air");
      await rcon("execute in fugu_hunt_arena run forceload remove 30 30 33 33");
      arenaTouched = false;
      await tpBot(bot, platform.cx + 0.5, platform.y, platform.cz + 0.5);
      return `arena reject=[${rej.slice(0, 120)}]; item unconsumed; no BARRIER; spot restored`;
    }, 180_000);

    await ctx.step("8. 砥石クラフト（BLACKSMITH Lv9拒否/Lv10成功・XP+20（ベース））", async () => {
      const bot = bots[BOT2];
      const tablePos = { x: platform.cx + 3, y: platform.y, z: platform.cz };
      const standPos = { x: tablePos.x + 0.5, y: platform.y, z: tablePos.z - 1.5 };
      const st9 = await setLevel(BOT2, "BLACKSMITH", 9);
      void st9;
      await rcon(`clear ${BOT2}`);
      await ctx.sleep(200);
      await rcon(`lifeadmin giveboss ${BOT2} iron_warden refined 1`);
      await rcon(`give ${BOT2} minecraft:iron_ingot 1`);
      await until("refined+iron in inventory", () => totalInventoryCount(bot) >= 2, 6_000, 120);
      await openCraftWindow(bot, tablePos, standPos);
      const rejMark = markMessages(bot);
      await placeTwoIntoGrid(bot, "netherite_ingot", "iron_ingot");
      await ctx.sleep(900);
      const lockedLine =
        messagesSince(bot, rejMark).find((l) => l.includes("鍛冶職人 Lv10 で解禁")) ||
        messagesSince(bot, 0).filter((l) => l.includes("鍛冶職人 Lv10 で解禁")).pop() ||
        "";
      const negResult = winSlots(bot)[0];
      await closeWindowSafe(bot);
      await ctx.sleep(300);
      if (negResult) {
        throw new Error(`Lv9 unexpectedly produced a boss tool result: ${negResult.name}`);
      }
      if (!lockedLine) {
        throw new Error("Lv9 tool craft produced no result but also no 鍛冶職人 Lv10 で解禁 notification");
      }
      if (countItem(bot, "netherite_ingot") < 1 || countItem(bot, "iron_ingot") < 1) {
        throw new Error(
          `Lv9 rejected craft consumed materials: netherite_ingot=${countItem(bot, "netherite_ingot")} iron_ingot=${countItem(bot, "iron_ingot")}`
        );
      }

      const st10 = await setLevel(BOT2, "BLACKSMITH", 10);
      const baseXp = st10.jobs.BLACKSMITH.xp;
      const expected = expectedXp(20, st10.mainJobs.includes("BLACKSMITH"));
      await openCraftWindow(bot, tablePos, standPos);
      await placeTwoIntoGrid(bot, "netherite_ingot", "iron_ingot");
      await until(
        "whetstone result in crafting result slot",
        () => {
          const it = winSlots(bot)[0];
          return it && it.name === "brick" ? it : null;
        },
        5_000,
        150
      );
      await bot.clickWindow(0, 0, 1); // shift-click take-out
      await ctx.sleep(500);
      await closeWindowSafe(bot);
      await ctx.sleep(400);
      const tool = await inventoryHasPdc(bot, PDC_TOOL_ID, "boss_whetstone");
      if (!tool.found) {
        throw new Error(`boss_whetstone tool_id PDC missing after craft: ${tool.last.slice(0, 500)}`);
      }
      await waitJobXpDelta(BOT2, "BLACKSMITH", baseXp, expected, "boss_tool");
      await checkBossParent(uuid2, "boss_tool", JOB.BLACKSMITH, expected, "boss_tool");
      return `Lv9 reject=[${lockedLine.slice(0, 120)}] (materials kept); Lv10 whetstone crafted; BLACKSMITH +${expected}xp`;
    }, 240_000);

    await ctx.step("9. 最終確認（ルーンXP不変・ボス親レコード総数）", async () => {
      await ctx.sleep(3_000);
      const after = lifeXpValues();
      const baseline = baselineLifeXp || [];
      const prefixSame = after.length >= baseline.length && baseline.every((v, i) => after[i] === v);
      const newEntriesZero = after.slice(baseline.length).every((v) => v === 0);
      if (!prefixSame || !newEntriesZero) {
        throw new Error(
          `players.yml life-xp changed during boss processing (rune XP must not increase): before=[${baseline.join(",")}] after=[${after.join(",")}]`
        );
      }
      if (after.length !== baseline.length) {
        ctx.note(`life-xp entries grew ${baseline.length}->${after.length} (new entries all zero; prefix unchanged)`);
      }
      const all = lQuery(
        "SELECT canonical_parent_id, action_key FROM life_activity_parents WHERE player_uuid IN (?,?) AND action_key LIKE 'boss_%'",
        [uuid1, uuid2]
      );
      const fresh = all.filter((r) => checkedBossParents.has(r.canonical_parent_id));
      if (fresh.length !== 4 || checkedBossParents.size !== 4) {
        throw new Error(
          `expected exactly 4 new boss parents this run, DB fresh=${fresh.length} checked=${checkedBossParents.size}`
        );
      }
      const actions = fresh.map((r) => r.action_key).sort().join(",");
      if (actions !== "boss_brew,boss_cook,boss_refine,boss_tool") {
        throw new Error(`unexpected boss parent action set: ${actions}`);
      }
      return `life-xp unchanged (${after.length} entries); boss parents=4 (boss_brew,boss_cook,boss_refine,boss_tool)`;
    }, 120_000);
  } finally {
    const note = (label, err) => ctx.note(`${label} cleanup note: ${err && err.message ? err.message : err}`);
    try {
      if (furnacePlaced && furnacePos && bots[BOT1]) {
        await removeFurnace(bots[BOT1], furnacePos.ax, furnacePos.ay, furnacePos.az, furnacePos.footprint).catch((e) =>
          note("furnace removal", e)
        );
      }
    } catch (err) {
      note("furnace removal", err);
    }
    try {
      await rcon("cook admin clearstations");
    } catch (err) {
      note("clearstations", err);
    }
    try {
      if (arenaTouched) {
        await rcon("execute in fugu_hunt_arena run fill 30 80 30 33 83 33 minecraft:air");
        await rcon("execute in fugu_hunt_arena run forceload remove 30 30 33 33");
      }
    } catch (err) {
      note("arena restore", err);
    }
    try {
      await clearPlatformArea();
    } catch (err) {
      note("platform clear", err);
    }
    for (const name of [BOT1, BOT2]) {
      try {
        await rcon(`clear ${name}`);
        await rcon(`effect clear ${name}`);
      } catch (err) {
        note(`inventory clear ${name}`, err);
      }
    }
    try {
      if (autoStirChanged && bots[BOT1]) {
        await playerCommand(
          bots[BOT1],
          "/alchemy toggle minigame",
          (t) => t.includes("かき混ぜミニゲームを ON にしました"),
          "alchemy minigame restore ON",
          15_000
        );
      }
    } catch (err) {
      note("alchemy minigame restore", err);
    }
    for (const handler of cleanupHandlers) {
      try {
        handler();
      } catch {
        // ignore listener detach failures
      }
    }
  }
}
