// B-248: ガチャ券確定天井（5 経路）＆本体 50 連＆既知 P0×2（B222-D011/D014）
// ライブ検証シナリオ。完全非 OP 一般 2-Bot（fugubot1/fugubot2）＋対象 UUID 明示 RCON（^OK 厳格検証）。
// 証拠は「入力・被験処理・台帳/受取差分」を分離し、演出を供給/保存の根拠にしない（設計書 §2）。
// 未承認または来歴未証明の経路（CHEST 強来歴なし / cast-net OFF）は OFF 負対照のみを合格条件とし、
// 稼働の正証拠とはしない。

import { spawnSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";

export const budgetMs = 30 * 60 * 1000;

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const CHAT_GAP_MS = 1_100;
const SOURCES = ["CHEST", "SILK", "FISHING", "CRAZY_MOB", "SLOT"];
const THRESHOLDS = { CHEST: 10, SILK: 10, CRAZY_MOB: 10, SLOT: 35 };

// B-248 専用アリーナ（検証スロット内・原状は finally で除去）
const AX = 20000;
const AY = 120;
const AZ = 20000;
const OPEN_POOL = { x0: AX + 8, x1: AX + 18, z0: AZ + 8, z1: AZ + 18 }; // 11x11 水深2・天井なし
const INDOOR_POOL = { x0: AX + 24, x1: AX + 34, z0: AZ + 8, z1: AZ + 18 }; // 屋根付き閉水域
const PLACED_CHEST = { x: AX + 2, y: AY, z: AZ + 4 };
const HOPPER = { x: AX + 2, y: AY, z: AZ + 7 };
const DARK_ROOM = { x0: AX - 12, x1: AX + 23, z0: AZ + 16, z1: AZ + 51, floorY: 210, topY: 214 };
// B248-9 自然スポーン待機地点：暗室屋根の真上（中心・垂直 28 ブロック = 床から 32 ブロック）。
// 全床面が待機地点から 3D 距離 32〜41 ブロックで [24, 128] スポーン球と mob-spawn-range に収容され、
// 地表・洞窟は 160+ ブロック下で圏外になる（bot1/bot2 ともここへ退避させる）。
const DARK_ROOM_WAIT = {
  x: Math.floor((DARK_ROOM.x0 + DARK_ROOM.x1) / 2),
  y: DARK_ROOM.topY + 28,
  z: Math.floor((DARK_ROOM.z0 + DARK_ROOM.z1) / 2),
};
const SILK_WALL1 = { x: AX, z0: AZ - 8, z1: AZ + 1, y0: AY, y1: AY + 1 }; // bot1 用（z: AZ-8..AZ+1・地上2段）
const SILK_WALL2 = { x: AX, z0: AZ + 24, z1: AZ + 33, y0: AY, y1: AY + 1 }; // bot2 用（地上2段）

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

let sqlScriptPath = null;
function sqlJson(db, sql, params) {
  if (!sqlScriptPath) {
    const script = [
      "import sqlite3, json, sys, time",
      "def _json_default(o):",
      "    if isinstance(o, (bytes, bytearray)):",
      "        return '<blob:' + str(len(o)) + '>'",
      "    return str(o)",
      "db, sql, params = sys.argv[1], sys.argv[2], json.loads(sys.argv[3])",
      'uri = "file:" + db + "?mode=ro"',
      "last = 'sqlite'",
      "for attempt in range(8):",
      "    try:",
      "        con = sqlite3.connect(uri, uri=True, timeout=8)",
      "        try:",
      "            cur = con.execute(sql, params)",
      "            cols = [d[0] for d in cur.description] if cur.description else []",
      "            print(json.dumps([dict(zip(cols, row)) for row in cur.fetchall()], ensure_ascii=True, default=_json_default))",
      "            break",
      "        finally:",
      "            con.close()",
      "    except sqlite3.OperationalError as err:",
      "        last = str(err)",
      "        if 'locked' not in last and 'busy' not in last:",
      "            raise",
      "        time.sleep(0.3)",
      "else:",
      "    raise SystemExit(last)",
      "",
    ].join("\n");
    sqlScriptPath = path.join(os.tmpdir(), `fugu-b248-sql-${process.pid}.py`);
    fs.writeFileSync(sqlScriptPath, script, "utf8");
  }
  const res = spawnSync("python", [sqlScriptPath, db.replaceAll("\\", "/"), sql, JSON.stringify(params || [])], {
    encoding: "utf8",
    windowsHide: true,
  });
  if (res.status !== 0) {
    throw new Error(`sqlite failed (${sql.slice(0, 80)}): ${(res.stderr || res.stdout || "").trim().slice(0, 400)}`);
  }
  return JSON.parse(res.stdout || "[]");
}

function rowVal(row, candidates) {
  if (!row || typeof row !== "object") return undefined;
  const keys = Object.keys(row);
  for (const cand of candidates) {
    const hit = keys.find((k) => k.toLowerCase() === cand.toLowerCase());
    if (hit !== undefined) return row[hit];
  }
  return undefined;
}

function parseCount(text) {
  const s = strip(text);
  if (s.includes("Test failed")) return 0;
  const m = s.match(/count:\s*(\d+)/i);
  if (m) return Number(m[1]);
  const m2 = s.match(/(\d+)/);
  return m2 ? Number(m2[1]) : 0;
}

export async function run(ctx) {
  const serverHome = process.env.FUGU_SERVER;
  assertVerify(serverHome);
  const gachaDir = path.join(serverHome, "plugins", "FuguGacha");
  const ledgerDb = path.join(gachaDir, "gacha-ledger.db");
  const casinoDb = path.join(gachaDir, "casino.db");
  const coreDb = path.join(serverHome, "plugins", "FuguCore", "fugu-core.db");
  const gachaConfigPath = path.join(gachaDir, "config.yml");

  let bot1 = null;
  let bot2 = null;
  let uuid1 = "";
  let uuid2 = "";
  let luckOn = false;
  const lastChatAt = new Map();

  async function rcon(command) {
    return strip(await ctx.rcon.command(command));
  }

  // ^OK 厳格検証：色コード除去後、行頭が "OK " で始まり期待パターンに一致すること。
  async function rconOk(command, expectRe, label) {
    const out = await rcon(command);
    const line = out.split(/\r?\n/).map((s) => s.trim()).find((s) => s.length > 0) || "";
    if (!/^OK\b/.test(line) || (expectRe && !expectRe.test(line))) {
      throw new Error(`${label || "RCON ^OK"} failed: cmd=[${command}] resp=[${line.slice(0, 300)}]`);
    }
    return line;
  }

  async function rconErr(command, expectRe, label) {
    const out = await rcon(command);
    const line = out.split(/\r?\n/).map((s) => s.trim()).find((s) => s.length > 0) || "";
    if (!/^ERR\b/.test(line) || (expectRe && !expectRe.test(line))) {
      throw new Error(`${label || "RCON ^ERR"} failed: cmd=[${command}] resp=[${line.slice(0, 300)}]`);
    }
    return line;
  }

  function parsePityGet(line) {
    const m = String(line).match(
      /^OK pity-drop-get ([0-9a-fA-F-]{36}) CHEST=(\d+)\/(\d+) SILK=(\d+)\/(\d+) FISHING=(\d+)\/(\d+) CRAZY_MOB=(\d+)\/(\d+) SLOT=(\d+)\/(\d+)$/
    );
    if (!m) throw new Error(`pity-drop-get parse failed: ${line}`);
    return {
      uuid: m[1].toLowerCase(),
      CHEST: [Number(m[2]), Number(m[3])],
      SILK: [Number(m[4]), Number(m[5])],
      FISHING: [Number(m[6]), Number(m[7])],
      CRAZY_MOB: [Number(m[8]), Number(m[9])],
      SLOT: [Number(m[10]), Number(m[11])],
    };
  }

  async function pityGet(uuid) {
    const line = await rconOk(`gacha pity drop get ${uuid}`, /^OK pity-drop-get /, "pity get");
    const parsed = parsePityGet(line);
    if (parsed.uuid !== String(uuid).toLowerCase()) {
      throw new Error(`pity get uuid mismatch: requested ${uuid} got ${line}`);
    }
    return parsed;
  }

  async function pitySet(uuid, source, count) {
    const re = new RegExp(`^OK pity-drop-set ${uuid} ${source}=${count}$`);
    return rconOk(`gacha pity drop set ${uuid} ${source} ${count}`, re, "pity set");
  }

  async function pityReset(uuid, source) {
    if (source === "ALL") {
      return rconOk(
        `gacha pity drop reset ${uuid} ALL`,
        new RegExp(`^OK pity-drop-reset ${uuid} CHEST=0 SILK=0 FISHING=0 CRAZY_MOB=0 SLOT=0$`),
        "pity reset ALL"
      );
    }
    return rconOk(
      `gacha pity drop reset ${uuid} ${source}`,
      new RegExp(`^OK pity-drop-reset ${uuid} ${source}=0$`),
      "pity reset"
    );
  }

  async function pause(bot) {
    const name = bot.username;
    const at = (lastChatAt.get(name) || 0) + CHAT_GAP_MS;
    const wait = at - Date.now();
    if (wait > 0) await ctx.sleep(wait);
    lastChatAt.set(name, Date.now());
  }

  async function chatCollect(bot, text, collectMs = 4000) {
    await pause(bot);
    const seen = [];
    const onMsg = (message) => seen.push(strip(message));
    bot.on("messagestr", onMsg);
    bot.chat(text);
    await ctx.sleep(collectMs);
    bot.removeListener("messagestr", onMsg);
    return seen.join("\n");
  }

  async function waitUntil(label, fn, timeoutMs = 20_000) {
    const deadline = Date.now() + timeoutMs;
    let lastErr = "";
    while (Date.now() < deadline) {
      try {
        if (await fn()) return true;
      } catch (err) {
        lastErr = String(err && err.message ? err.message : err);
      }
      await ctx.sleep(300);
    }
    throw new Error(`timeout waiting for ${label}${lastErr ? `: ${lastErr}` : ""}`);
  }

  function isBotDead(bot) {
    return !bot || !(bot.health > 0);
  }

  // 死亡した Bot をリスポーンさせ生存を確認してから返す（give/掘削/tp の前提条件）。
  // 戻り値 true = 死亡から回復した（死亡でインベントリを失うため再装備が必要）。
  async function ensureAlive(bot, label = "", refreshEffect = true) {
    if (!bot) return false;
    let respawned = false;
    if (isBotDead(bot)) {
      respawned = true;
      ctx.note(`ensureAlive: ${bot.username} dead (health=${bot.health}) ${label} -> respawn`);
      for (let attempt = 0; attempt < 3 && isBotDead(bot); attempt++) {
        try {
          bot.respawn();
        } catch {
          // respawn 競合時は無視して生存待ちを続ける
        }
        const deadline = Date.now() + 10_000;
        while (Date.now() < deadline && isBotDead(bot)) await ctx.sleep(250);
      }
      if (isBotDead(bot)) throw new Error(`ensureAlive failed for ${bot.username} (health=${bot.health}) ${label}`);
      await ctx.sleep(600);
    }
    if (refreshEffect) {
      await rcon(`effect give ${bot.username} minecraft:resistance 9999 4 true`);
    }
    return respawned;
  }

  function attachDeathRespawn(bot) {
    bot.on("death", async () => {
      ctx.note(`death event: ${bot.username} -> auto respawn`);
      await ctx.sleep(800);
      if (isBotDead(bot)) {
        try {
          bot.respawn();
        } catch {
          // ignore: ensureAlive 側と競合しても無害
        }
      }
    });
  }

  // 足場ブロックを先に fill し、その上へ tp する（落下死防止）。y は足元座標。
  async function safeTp(bot, x, y, z, label = "", refreshEffect = false) {
    await ensureAlive(bot, label || "safeTp", refreshEffect);
    const bx = Math.floor(x);
    const by = Math.floor(y);
    const bz = Math.floor(z);
    await rcon(`fill ${bx - 1} ${by - 1} ${bz - 1} ${bx + 1} ${by - 1} ${bz + 1} minecraft:stone`);
    await rcon(`tp ${bot.username} ${x} ${y} ${z}`);
    await ctx.sleep(150);
  }

  function countItem(bot, name) {
    if (!bot) return 0;
    return bot.inventory
      .items()
      .filter((i) => i && i.name === name)
      .reduce((s, i) => s + i.count, 0);
  }

  function vec(bot, x, y, z) {
    const Position = bot.entity.position.constructor;
    return new Position(x, y, z);
  }

  function blockAt(bot, x, y, z) {
    try {
      const b = bot.blockAt(vec(bot, x, y, z));
      return b && b.name !== "air" ? b : null;
    } catch {
      return null;
    }
  }

  async function equipNamed(bot, itemName, dest = "hand") {
    await ensureAlive(bot, `equip ${itemName}`, false);
    const deadline = Date.now() + 8_000;
    let item = null;
    while (Date.now() < deadline) {
      item = bot.inventory.items().find((i) => i.name === itemName);
      if (item) break;
      await ctx.sleep(150);
    }
    if (!item) throw new Error(`no ${itemName} in ${bot.username} inventory`);
    if (dest === "hand" && item.slot >= 36 && item.slot <= 44) {
      bot.setQuickBarSlot(item.slot - 36);
    } else {
      await bot.equip(item, dest);
    }
    await ctx.sleep(200);
    return item;
  }

  function findEntities(bot, name, maxDist = 32) {
    const out = [];
    const bp = bot.entity.position;
    for (const e of Object.values(bot.entities || {})) {
      if (!e || e.name !== name) continue;
      if (bp.distanceTo(e.position) <= maxDist) out.push(e);
    }
    return out.sort((a, b) => bp.distanceTo(a.position) - bp.distanceTo(b.position));
  }

  async function xpTotal(botName) {
    const out = await rcon(`data get entity ${botName} XpTotal`);
    const m = String(out ?? "").match(/entity data:\s*(-?\d+)/);
    if (!m) throw new Error(`xp query parse failed: ${out}`);
    return Number(m[1]);
  }

  async function entityCountAt(selector) {
    const out = await rcon(`execute if entity ${selector}`);
    return parseCount(out);
  }

  function ledgerQuery(sql, params = []) {
    return sqlJson(ledgerDb, sql, params);
  }

  function tableNames(db) {
    return new Set(sqlJson(db, "SELECT name FROM sqlite_master WHERE type='table'").map((r) => r.name));
  }

  function attemptCount(source, uuid) {
    try {
      const rows = ledgerQuery(
        "SELECT COUNT(*) AS c FROM drop_attempts WHERE source_id = ? AND player_uuid = ?",
        [source, uuid]
      );
      return Number(rows[0].c);
    } catch {
      const rows = ledgerQuery("SELECT COUNT(*) AS c FROM drop_attempts");
      ctx.note(`attemptCount fallback (columns differ?): ${JSON.stringify(rows[0])}`);
      return Number(rows[0].c);
    }
  }

  function latestAttempt(source, uuid) {
    const rows = ledgerQuery(
      "SELECT * FROM drop_attempts WHERE source_id = ? AND player_uuid = ? ORDER BY rowid DESC LIMIT 1",
      [source, uuid]
    );
    return rows.length ? rows[0] : null;
  }

  function counterStreak(uuid, source) {
    const rows = ledgerQuery("SELECT * FROM drop_pity_counters WHERE player_uuid = ? AND source_id = ?", [uuid, source]);
    if (!rows.length) return null;
    const v = rowVal(rows[0], ["miss_streak", "streak", "consecutive_misses", "count", "pity_streak", "value"]);
    return v === undefined ? null : Number(v);
  }

  function readGachaConfig() {
    if (!fs.existsSync(gachaConfigPath)) return "";
    return fs.readFileSync(gachaConfigPath, "utf8");
  }

  // drop-pity.<section>.enabled / cast-net-enabled を簡易 YAML 走査で読む（無ければ null）。
  function pitySectionFlag(configText, section, key) {
    const lines = String(configText).split(/\r?\n/);
    for (let i = 0; i < lines.length; i++) {
      const m = lines[i].match(/^(\s*)(\S[^:#]*):\s*$/);
      if (!m) continue;
      if (m[2].trim() !== section) continue;
      const indent = m[1].length;
      for (let j = i + 1; j < Math.min(lines.length, i + 10); j++) {
        const km = lines[j].match(/^(\s*)([\w-]+):\s*(true|false)\s*(?:#.*)?$/);
        if (km && km[1].length > indent && km[2] === key) return km[3] === "true";
        if (km && km[1].length <= indent) break;
      }
    }
    return null;
  }

  // drop-pity.<section>.<key> の整数値（無ければ null）。pitySectionFlag と同じ簡易 YAML 走査。
  function pitySectionInt(configText, section, key) {
    const lines = String(configText).split(/\r?\n/);
    for (let i = 0; i < lines.length; i++) {
      const m = lines[i].match(/^(\s*)(\S[^:#]*):\s*$/);
      if (!m) continue;
      if (m[2].trim() !== section) continue;
      const indent = m[1].length;
      for (let j = i + 1; j < Math.min(lines.length, i + 10); j++) {
        const km = lines[j].match(/^(\s*)([\w-]+):\s*(-?\d+)\s*(?:#.*)?$/);
        if (km && km[1].length > indent && km[2] === key) return Number(km[3]);
        if (km && km[1].length <= indent) break;
      }
    }
    return null;
  }

  function resolveBotUuid(bot) {
    const cand = (bot.player && bot.player.uuid) || bot.uuid || "";
    const s = String(cand).toLowerCase();
    if (/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/.test(s)) return s;
    throw new Error(`cannot resolve uuid for ${bot.username}: [${cand}]`);
  }

  async function attackUntilDead(bot, entity, timeoutMs = 45_000) {
    const deadline = Date.now() + timeoutMs;
    let lastPos = entity.position.clone();
    while (Date.now() < deadline) {
      const cur = bot.entities[entity.id];
      if (!cur) return lastPos;
      lastPos = cur.position.clone();
      const d = bot.entity.position.distanceTo(cur.position);
      if (d > 3.2) {
        await rcon(
          `tp ${bot.username} ${cur.position.x.toFixed(2)} ${Math.max(cur.position.y, 1).toFixed(2)} ${cur.position.z.toFixed(2)}`
        );
        await ctx.sleep(250);
      }
      try {
        await bot.lookAt(cur.position.offset(0, (cur.height || 1) * 0.7, 0), true);
      } catch {
        // lookAt は失敗しても攻撃を続行
      }
      bot.attack(cur);
      await ctx.sleep(650);
    }
    throw new Error(`kill timeout: ${entity.name} for ${bot.username}`);
  }

  async function buildArena() {
    // 暗室（DARK_ROOM）と自然スポーン待機地点（DARK_ROOM_WAIT・屋根真上）の双方を forceload 範囲内にする。
    await rcon(
      `forceload add ${Math.min(AX - 16, DARK_ROOM.x0 - 2)} ${AZ - 14} ${Math.max(AX + 40, DARK_ROOM.x1 + 2)} ${Math.max(AZ + 40, DARK_ROOM.z1 + 2)}`
    );
    // 基盤床
    await rcon(`fill ${AX - 12} ${AY - 1} ${AZ - 14} ${AX + 40} ${AY - 1} ${AZ + 40} minecraft:stone`);
    // 開水域プール（11x11・水深2・上空露出）：先に完全な石の外枠壁を作り、水の溢れ・流水化を防ぐ
    await rcon(
      `fill ${OPEN_POOL.x0} ${AY - 1} ${OPEN_POOL.z0} ${OPEN_POOL.x1} ${AY - 1} ${OPEN_POOL.z1} minecraft:stone`
    );
    await rcon(
      `fill ${OPEN_POOL.x0 - 1} ${AY} ${OPEN_POOL.z0 - 1} ${OPEN_POOL.x1 + 1} ${AY + 1} ${OPEN_POOL.z1 + 1} minecraft:stone`
    );
    await rcon(
      `fill ${OPEN_POOL.x0} ${AY} ${OPEN_POOL.z0} ${OPEN_POOL.x1} ${AY + 1} ${OPEN_POOL.z1} minecraft:water`
    );
    // 屋内閉水域プール（屋根付き）：外枠壁で閉じ、内側を静止水で満たす
    await rcon(
      `fill ${INDOOR_POOL.x0} ${AY - 1} ${INDOOR_POOL.z0} ${INDOOR_POOL.x1} ${AY - 1} ${INDOOR_POOL.z1} minecraft:stone`
    );
    await rcon(
      `fill ${INDOOR_POOL.x0 - 1} ${AY} ${INDOOR_POOL.z0 - 1} ${INDOOR_POOL.x1 + 1} ${AY + 1} ${INDOOR_POOL.z1 + 1} minecraft:stone`
    );
    await rcon(
      `fill ${INDOOR_POOL.x0} ${AY} ${INDOOR_POOL.z0} ${INDOOR_POOL.x1} ${AY + 1} ${INDOOR_POOL.z1} minecraft:water`
    );
    await rcon(
      `fill ${INDOOR_POOL.x0 - 2} ${AY + 4} ${INDOOR_POOL.z0 - 2} ${INDOOR_POOL.x1 + 2} ${AY + 4} ${INDOOR_POOL.z1 + 2} minecraft:stone`
    );
    // 釣り立ち台は両プール共通で外枠西壁の上面（x = pool.x0 - 0.5, y = AY + 2, z = AZ + 13.5）とする。
    // 乾いた石の上から東 (+X) の静止水面へ pool.x0+4.5 付近を安定して狙える（別途の西岸足場は作らない）。
    // 暗室（高空・光源なし自然スポーン領域）
    await rcon(
      `fill ${DARK_ROOM.x0 - 1} ${DARK_ROOM.floorY - 1} ${DARK_ROOM.z0 - 1} ${DARK_ROOM.x1 + 1} ${DARK_ROOM.floorY - 1} ${DARK_ROOM.z1 + 1} minecraft:stone`
    );
    await rcon(
      `fill ${DARK_ROOM.x0} ${DARK_ROOM.floorY} ${DARK_ROOM.z0} ${DARK_ROOM.x1} ${DARK_ROOM.topY} ${DARK_ROOM.z1} minecraft:air`
    );
    await rcon(
      `fill ${DARK_ROOM.x0 - 1} ${DARK_ROOM.floorY} ${DARK_ROOM.z0 - 1} ${DARK_ROOM.x1 + 1} ${DARK_ROOM.topY} ${DARK_ROOM.z1 + 1} minecraft:stone`
    );
    // 天井行 (topY) は石のまま残し完全密閉する（光が入ると自然スポーンしない）
    await rcon(
      `fill ${DARK_ROOM.x0} ${DARK_ROOM.floorY} ${DARK_ROOM.z0} ${DARK_ROOM.x1} ${DARK_ROOM.topY - 1} ${DARK_ROOM.z1} minecraft:air`
    );
    // B248-9 自然スポーン待機足場（3x3 石）：暗室屋根の真上（中心・垂直 28 ブロック先）。
    // 足元（y = DARK_ROOM_WAIT.y - 1）とその下（DARK_ROOM_WAIT.y - 2）まで石で支え、上部は空けて落下・埋没を防ぐ。
    await rcon(
      `fill ${DARK_ROOM_WAIT.x - 1} ${DARK_ROOM_WAIT.y} ${DARK_ROOM_WAIT.z - 1} ${DARK_ROOM_WAIT.x + 1} ${DARK_ROOM_WAIT.y + 2} ${DARK_ROOM_WAIT.z + 1} minecraft:air`
    );
    await rcon(
      `fill ${DARK_ROOM_WAIT.x - 1} ${DARK_ROOM_WAIT.y - 2} ${DARK_ROOM_WAIT.z - 1} ${DARK_ROOM_WAIT.x + 1} ${DARK_ROOM_WAIT.y - 1} ${DARK_ROOM_WAIT.z + 1} minecraft:stone`
    );
    // 牛ペン（柵）
    await rcon(`fill ${AX - 6} ${AY} ${AZ - 6} ${AX - 4} ${AY + 1} ${AZ - 4} minecraft:oak_fence`);
    await rcon(`fill ${AX - 6} ${AY} ${AZ - 2} ${AX - 4} ${AY + 1} ${AZ - 2} minecraft:oak_fence`);
    await rcon(`setblock ${AX - 6} ${AY} ${AZ - 5} minecraft:oak_fence`);
    await rcon(`setblock ${AX - 4} ${AY} ${AZ - 5} minecraft:oak_fence`);
    // シルク用石壁（/fill は BlockPlace ではないため player-placed 判定外＝適格）
    for (const w of [SILK_WALL1, SILK_WALL2]) {
      await rcon(`fill ${w.x} ${w.y0} ${w.z0} ${w.x} ${w.y1} ${w.z1} minecraft:stone`);
    }
    // 設置箱の負対照は setblock では置かない（サーバー設置箱は設置印を持たず正対照化する）。
    // Bot の実ブロック設置（BlockPlace）で B248-2 が置く。ホッパー・作業台・かまど・クラフター
    await rcon(`setblock ${PLACED_CHEST.x} ${PLACED_CHEST.y} ${PLACED_CHEST.z} minecraft:air`);
    await rcon(`setblock ${HOPPER.x} ${HOPPER.y} ${HOPPER.z} minecraft:hopper`);
    await rcon(`setblock ${AX + 2} ${AY} ${AZ + 10} minecraft:crafting_table`);
    await rcon(`setblock ${AX + 2} ${AY} ${AZ + 12} minecraft:furnace`);
    await rcon(`setblock ${AX + 2} ${AY} ${AZ + 14} minecraft:crafter`);
    await rcon("time set day");
    await rcon("weather clear");
  }

  try {
    await ctx.step("B248-0 プラグイン・台帳DB・非OP 2-Bot 参加と UUID 確定", async () => {
      const line = await ctx.log.waitFor(/FuguGacha enabled/, 30_000).catch(() => "");
      ctx.note(`gacha-enabled-log: ${String(line).slice(0, 120)}`);
      bot1 = await ctx.bots.join(BOT1, 90_000);
      bot2 = await ctx.bots.join(BOT2, 90_000);
      await ctx.sleep(1_000);
      attachDeathRespawn(bot1);
      attachDeathRespawn(bot2);
      await ensureAlive(bot1, "B248-0 join直後", true);
      await ensureAlive(bot2, "B248-0 join直後", true);
      // 完全非 OP を明示（前回実行で OP 残存していても剥奪）
      await rcon(`deop ${BOT1}`);
      await rcon(`deop ${BOT2}`);
      await rcon(`gamemode survival ${BOT1}`);
      await rcon(`gamemode survival ${BOT2}`);
      await rcon(`clear ${BOT1}`);
      await rcon(`clear ${BOT2}`);
      uuid1 = resolveBotUuid(bot1);
      uuid2 = resolveBotUuid(bot2);
      if (uuid1 === uuid2) throw new Error(`bot uuid collision: ${uuid1}`);

      const pluginsOut = await rcon("plugins");
      for (const req of ["FuguGacha", "FuguCore"]) {
        if (!pluginsOut.includes(req)) throw new Error(`missing plugin ${req}: ${pluginsOut.slice(0, 300)}`);
      }
      ctx.note(`plugins mentions enchant/mob/rpg: ${pluginsOut.slice(0, 400)}`);

      if (!fs.existsSync(ledgerDb)) throw new Error(`missing gacha-ledger.db (new jar not deployed?): ${ledgerDb}`);
      const tables = tableNames(ledgerDb);
      // B-279 D1: schema v2 の新テーブル2件も必須要件に加える（移行失敗時は早期に落とす）。
      for (const t of [
        "drop_pity_counters",
        "drop_attempts",
        "delivery_entitlements",
        "ticket_consumptions",
        "slot_spins",
        "gacha_pull_history",
        "gokujo_prepare_attempts",
      ]) {
        if (!tables.has(t)) throw new Error(`missing ledger table ${t}; tables=${[...tables].join(",")}`);
      }
      const integ = sqlJson(ledgerDb, "PRAGMA integrity_check")[0];
      if (String(rowVal(integ, ["integrity_check"]) || "").toLowerCase() !== "ok") {
        throw new Error(`ledger integrity_check failed: ${JSON.stringify(integ)}`);
      }

      // 非 OP 証明：管理コマンドは権限拒否で返ること
      const denied = await chatCollect(bot1, `/gacha admin payments list ${uuid1}`, 5_000);
      ctx.note(`non-op denial probe: ${denied.slice(0, 200)}`);
      if (!/権限|拒否|PERMISSION|ERR|deny/i.test(denied)) {
        throw new Error(`expected permission denial for non-OP bot, got: ${denied.slice(0, 200)}`);
      }

      await ensureAlive(bot1, "B248-0 arena準備前", true);
      await ensureAlive(bot2, "B248-0 arena準備前", true);
      await buildArena();
      await safeTp(bot1, AX + 0.5, AY + 1, AZ + 0.5, "B248-0 初期tp", true);
      await safeTp(bot2, AX + 0.5, AY + 1, AZ + 2.5, "B248-0 初期tp", true);
      await rcon(`fugujobs grant ${BOT1} 20000`);
      await rcon(`fugujobs grant ${BOT2} 20000`);
      await ctx.sleep(800);
      return `uuid1=${uuid1} uuid2=${uuid2} ledger-tables ok`;
    }, 180_000);

    await ctx.step("B248-1 RCON pity drop get/set/reset ^OK 厳格検証と不正入力負対照", async () => {
      const g1 = await pityGet(uuid1);
      const g2 = await pityGet(uuid2);
      // GachaDropPityPolicy.threshold(): chest.enabled=false（同梱既定）のとき CHEST 閾値は 0。
      // B248-2 と同じ設定判定で期待値を決め、既定 OFF でも enabled でも自己矛盾しないようにする。
      const cfg = readGachaConfig();
      const chestEnabled = pitySectionFlag(cfg, "chest", "enabled");
      const chestThresholdCfg = pitySectionInt(cfg, "chest", "threshold");
      const expectedChestThreshold =
        chestEnabled === true && (chestThresholdCfg === null || chestThresholdCfg > 0)
          ? chestThresholdCfg ?? THRESHOLDS.CHEST
          : 0;
      ctx.note(
        `config drop-pity.chest.enabled=${chestEnabled} threshold=${chestThresholdCfg} expected CHEST=${expectedChestThreshold}`
      );
      if (g1.CHEST[1] !== expectedChestThreshold || g1.SILK[1] !== 10 || g1.CRAZY_MOB[1] !== 10 || g1.SLOT[1] !== 35) {
        throw new Error(
          `unexpected thresholds in get: ${JSON.stringify(g1)} (expected CHEST threshold=${expectedChestThreshold})`
        );
      }
      if (!(g1.FISHING[1] >= 12 && g1.FISHING[1] <= 50)) throw new Error(`FISHING threshold out of range: ${g1.FISHING[1]}`);

      await pitySet(uuid1, "CHEST", 9);
      let cur = await pityGet(uuid1);
      if (cur.CHEST[0] !== 9) throw new Error(`set CHEST=9 not reflected: ${JSON.stringify(cur.CHEST)}`);
      await pityReset(uuid1, "CHEST");
      cur = await pityGet(uuid1);
      if (cur.CHEST[0] !== 0) throw new Error(`reset CHEST not reflected: ${JSON.stringify(cur.CHEST)}`);
      await pityReset(uuid1, "ALL");
      cur = await pityGet(uuid1);
      for (const s of SOURCES) {
        if (cur[s][0] !== 0) throw new Error(`reset ALL left ${s}=${cur[s][0]}`);
      }

      await rconErr(`gacha pity drop set ${uuid1} CHEST -1`, /^ERR NEGATIVE_COUNT\b/, "negative count");
      await rconErr(`gacha pity drop set ${uuid1} CHEST 10001`, /^ERR INVALID_COUNT\b/, "over-max count");
      await rconErr(`gacha pity drop set ${uuid1} CHEST abc`, /^ERR INVALID_COUNT\b/, "non-integer count");
      await rconErr(`gacha pity drop set ${uuid1} BOGUS 1`, /^ERR INVALID_SOURCE\b/, "bad source");
      await rconErr(`gacha pity drop get b248nosuchplayer999`, /^ERR UNKNOWN_PLAYER\b/, "unknown player");
      // UUID 明示（未参加の専用 UUID でも get は受理されること）
      const iso = await pityGet("00000000-0000-4000-8000-00000000b248");
      ctx.note(`isolation-uuid get thresholds: ${JSON.stringify(iso)}`);
      return `get/set/reset ^OK + ERR codes (NEGATIVE/INVALID_COUNT/INVALID_SOURCE/UNKNOWN_PLAYER) ok`;
    }, 120_000);

    await ctx.step("B248-2 CHEST: 設置箱負対照＋旧箱/強来歴（enabled の場合のみ正証拠）", async () => {
      const cfg = readGachaConfig();
      const chestEnabled = pitySectionFlag(cfg, "chest", "enabled");
      ctx.note(`config drop-pity.chest.enabled=${chestEnabled}`);
      await pitySet(uuid1, "CHEST", 9);

      // 設置箱負対照の正統化：setblock ではなく Bot の実ブロック設置（BlockPlace）で置く。
      // サーバー設置箱は設置印を持たないため、それを開けて進まないことは設置印拒否の
      // 証拠にならない。BlockPlace 経由なら player-placed の設置印が実際に付く。
      await rcon(`clear ${BOT1}`);
      await rcon(`give ${BOT1} minecraft:chest 1`);
      await ctx.sleep(400);
      let botPlacedChestOk = false;
      for (let attempt = 0; attempt < 3 && !botPlacedChestOk; attempt++) {
        await rcon(`tp ${BOT1} ${PLACED_CHEST.x + 0.5} ${PLACED_CHEST.y + 1} ${PLACED_CHEST.z + 1.5}`);
        await ctx.sleep(400);
        await equipNamed(bot1, "chest", "hand");
        const floorBlock = blockAt(bot1, PLACED_CHEST.x, PLACED_CHEST.y - 1, PLACED_CHEST.z);
        if (!floorBlock) throw new Error("placed chest floor block missing (arena broken)");
        try {
          await bot1.lookAt(vec(bot1, PLACED_CHEST.x + 0.5, PLACED_CHEST.y + 0.5, PLACED_CHEST.z + 0.5), true);
          await bot1.placeBlock(floorBlock, vec(bot1, 0, 1, 0));
        } catch (err) {
          ctx.note(`bot placeBlock attempt ${attempt} failed: ${String(err && err.message ? err.message : err).slice(0, 160)}`);
        }
        await ctx.sleep(800);
        const placedNow = blockAt(bot1, PLACED_CHEST.x, PLACED_CHEST.y, PLACED_CHEST.z);
        botPlacedChestOk = !!placedNow && placedNow.name === "chest";
        ctx.note(`bot-placed chest attempt ${attempt}: placed=${botPlacedChestOk}`);
      }
      if (!botPlacedChestOk) {
        throw new Error("bot could not place chest via BlockPlace (placed-mark negative control setup broken)");
      }

      // 設置箱（player-placed）は常に対象外：開けてもカウンタが進まないこと
      await rcon(`tp ${BOT1} ${PLACED_CHEST.x + 0.5} ${PLACED_CHEST.y + 1} ${PLACED_CHEST.z + 1.5}`);
      await ctx.sleep(400);
      const chestBlock = blockAt(bot1, PLACED_CHEST.x, PLACED_CHEST.y, PLACED_CHEST.z);
      if (!chestBlock) throw new Error("placed chest block not found at arena");
      await bot1.lookAt(chestBlock.position.offset(0.5, 0.5, 0.5), true);
      await bot1.activateBlock(chestBlock);
      await ctx.sleep(1_200);
      if (bot1.currentWindow) bot1.closeWindow(bot1.currentWindow);
      await ctx.sleep(500);
      let cur = await pityGet(uuid1);
      if (cur.CHEST[0] !== 9) {
        throw new Error(`player-placed chest advanced CHEST pity: ${JSON.stringify(cur.CHEST)} (expected stay 9)`);
      }

      if (chestEnabled !== true) {
        // OFF 負対照：天井非進行＋通常抽選は既存経路のみ（SUPPLY_ZERO との分離集計があれば記録）
        let metricNote = "metrics table probe skipped";
        try {
          const rows = ledgerQuery("SELECT * FROM drop_pity_metrics WHERE source_id = 'CHEST'");
          metricNote = JSON.stringify(rows).slice(0, 300);
        } catch (err) {
          metricNote = `metrics probe: ${String(err.message || err).slice(0, 160)}`;
        }
        await pityReset(uuid1, "CHEST");
        return `CHEST OFF (enabled=${chestEnabled}): placed-chest negative ok, counter stayed 9; ${metricNote}`;
      }

      // enabled の場合のみ：新規生成チャンク内の自然箱を探し、10 個目確定＋2 人目独立開封負対照
      await ensureAlive(bot1, "B248-2 natural chest探索前", true);
      await ensureAlive(bot2, "B248-2 natural chest探索前", true);
      let natural = null;
      const searchBases = [
        [30000, 32000],
        [-30000, 32000],
        [32000, -30000],
        [-32000, -30000],
      ];
      outer: for (const [bx, bz] of searchBases) {
        for (let i = 0; i < 6 && !natural; i++) {
          const tx = bx + (i % 3) * 96 - 96;
          const tz = bz + Math.floor(i / 3) * 96 - 48;
          await rcon(`forceload add ${tx - 16} ${tz - 16} ${tx + 16} ${tz + 16}`);
          await rcon(`tp ${BOT1} ${tx + 0.5} 200 ${tz + 0.5}`);
          await ctx.sleep(2_500);
          try {
            const found = bot1.findBlocks({ matching: (b) => b.name === "chest", maxDistance: 40, count: 1 });
            if (found && found.length) natural = found[0].position;
          } catch {
            // findBlocks 失敗時は次地点へ
          }
          await rcon(`forceload remove ${tx - 16} ${tz - 16} ${tx + 16} ${tz + 16}`);
        }
        if (natural) break outer;
      }
      if (!natural) {
        throw new Error("CHEST enabled but no natural chest found in fresh chunks (capture independent provenance fixture before Gate 3 rerun)");
      }
      const papersBefore = countItem(bot1, "paper");
      await rcon(`tp ${BOT1} ${natural.x + 0.5} ${natural.y + 1} ${natural.z + 1.5}`);
      await ctx.sleep(600);
      const nb = blockAt(bot1, natural.x, natural.y, natural.z);
      if (!nb) throw new Error(`natural chest vanished at ${natural.x},${natural.y},${natural.z}`);
      await bot1.lookAt(nb.position.offset(0.5, 0.5, 0.5), true);
      await bot1.activateBlock(nb);
      await ctx.sleep(1_500);
      if (bot1.currentWindow) bot1.closeWindow(bot1.currentWindow);
      cur = await pityGet(uuid1);
      const row = latestAttempt("CHEST", uuid1);
      const outcome = row ? String(rowVal(row, ["outcome_category", "outcome", "result", "category"]) || "") : "";
      ctx.note(`natural chest attempt outcome=${outcome} papers ${papersBefore}->${countItem(bot1, "paper")}`);
      if (cur.CHEST[0] !== 0) throw new Error(`CHEST pity did not reset after natural 10th open: ${JSON.stringify(cur.CHEST)}`);
      if (!/PITY|GUARANTEE|天井/i.test(outcome) && countItem(bot1, "paper") <= papersBefore) {
        throw new Error(`CHEST natural open produced neither pity outcome nor ticket; outcome=[${outcome}]`);
      }
      // 2 人目が同じ箱を開けても天井は再発動しない（claim 済み）
      await pitySet(uuid2, "CHEST", 9);
      await rcon(`tp ${BOT2} ${natural.x - 0.5} ${natural.y + 1} ${natural.z + 0.5}`);
      await ctx.sleep(600);
      const nb2 = blockAt(bot2, natural.x, natural.y, natural.z);
      if (nb2) {
        await bot2.lookAt(nb2.position.offset(0.5, 0.5, 0.5), true);
        await bot2.activateBlock(nb2);
        await ctx.sleep(1_200);
        if (bot2.currentWindow) bot2.closeWindow(bot2.currentWindow);
      }
      const cur2 = await pityGet(uuid2);
      if (cur2.CHEST[0] !== 9) throw new Error(`second opener re-triggered CHEST pity: ${JSON.stringify(cur2.CHEST)}`);
      return `CHEST enabled natural 10th granted (outcome=${outcome}), second-opener claim negative ok`;
    }, 420_000);

    await ctx.step("B248-3 SILK: onSilkChestProc 確率通過直後のみ計上（非発動破壊は非進行）", async () => {
      await pityReset(uuid1, "SILK");
      await pityReset(uuid2, "SILK");
      await pitySet(uuid1, "SILK", 9);
      await pitySet(uuid2, "SILK", 9);
      await ensureAlive(bot1, "B248-3 開始", true);
      await ensureAlive(bot2, "B248-3 開始", true);
      await rcon(`clear ${BOT1}`);
      await rcon(`clear ${BOT2}`);
      // 両手シルク高レベル pickaxe（softCap 2048/手・合計最大 4096 → 発動上限 0.4096%/ブロック）
      // バニラ give の enchantments コンポーネントは MC 26.2 で [1:255]（2048 は拒否）のため使わない。
      // FuguEnchantBridge 公式管理コマンドで付与する：真レベル 2048 は PDC
      // fugu:enchant_true_silk_touch（＋ legacy fugu:enchant_true_level/enchant_true_key）に保存され、
      // バニラ格納分は 255 にクランプされる。EnchantHands→EnchantLevels.level() は hasEnchant 時
      // その PDC を vanilla 格納分より優先して読む（EnchantGiveItems / EnchantTrueLevels 参照）。
      // fuguenchant give は 1 コマンド 1 エンチャントのため efficiency は付かないが、haste X で補う。
      async function giveSilkPick(bot) {
        await ensureAlive(bot, "giveSilkPick", true);
        for (let n = 1; n <= 2; n++) {
          let out;
          try {
            out = await rcon(`fuguenchant give diamond_pickaxe silk_touch 2048 ${bot.username}`);
          } catch (err) {
            throw new Error(
              `fuguenchant give silk pickaxe rcon error for ${bot.username}: ${String(err && err.message ? err.message : err).slice(0, 200)}`
            );
          }
          ctx.note(`fuguenchant give silk pick #${n} resp ${bot.username}: ${out.slice(0, 240)}`);
          if (/unknown|error|expected|incorrect|malformed|failed|invalid|構文|不明|権限|オンラインでない|レベルは|禁止された/i.test(out)) {
            throw new Error(`fuguenchant give silk pickaxe #${n} failed for ${bot.username}: resp=[${out.slice(0, 240)}]`);
          }
          await waitUntil(
            `${bot.username} silk pickaxe x${n} arrival`,
            () =>
              bot.inventory
                .items()
                .filter((i) => i.name === "diamond_pickaxe")
                .reduce((s, i) => s + i.count, 0) >= n,
            8_000
          );
          // 1本ずつ取得後に haste を付与（両手装備後にも再付与する）
          await rcon(`effect give ${bot.username} minecraft:haste 900 30 true`);
        }
        const picks = bot.inventory.items().filter((i) => i.name === "diamond_pickaxe");
        await bot.equip(picks[picks.length - 1], "off-hand").catch(() => {});
        await equipNamed(bot, "diamond_pickaxe", "hand");
        await ctx.sleep(300);
        // 装備後に haste を付与（efficiency が付かなくても石を爆速で掘れるように）
        await rcon(`effect give ${bot.username} minecraft:haste 900 30 true`);
        // SelectedItem 確認：fuguenchant の PDC 表現に合わせて過剰失敗しない。
        // EnchantHands が読む真レベルは PDC fugu:enchant_true_silk_touch=2048（または legacy
        // enchant_true_level=2048 ＋ enchant_true_key に silk_touch）、バニラ enchantments は
        // クランプされた silk_touch=255 が期待形状。いずれかが見えれば OKとし、見えなくても
        // 応答エラーチェック＋インベントリ到着（×2）で検証済みのため警告のみ（即失敗しない）。
        try {
          const dataOut = await rcon(`data get entity ${bot.username} SelectedItem`);
          ctx.note(`silk pick SelectedItem ${bot.username}: ${dataOut.slice(0, 300)}`);
          const pdcMatch = dataOut.match(/enchant_true_silk_touch"?\s*:\s*(\d+)/);
          const legacyMatch = dataOut.match(/enchant_true_level"?\s*:\s*(\d+)/);
          const legacyKeyOk = /enchant_true_key"?\s*:\s*"[^"]*silk_touch"/.test(dataOut);
          const vanillaMatch = dataOut.match(/silk_touch"?\s*:\s*(\d+)/);
          if (
            (pdcMatch && pdcMatch[1] === "2048") ||
            (legacyMatch && legacyMatch[1] === "2048" && legacyKeyOk)
          ) {
            ctx.note(`silk pick PDC true level 2048 confirmed for ${bot.username} (EnchantHands readable)`);
          } else if (vanillaMatch && vanillaMatch[1] === "255") {
            ctx.note(
              `WARNING silk pick vanilla-clamped silk_touch=255 for ${bot.username}, PDC 2048 not parseable from data get (fuguenchant resp + arrival verified)`
            );
          } else {
            ctx.note(
              `WARNING silk_touch PDC/vanilla level not parseable from data get for ${bot.username} (fuguenchant resp + arrival verified)`
            );
          }
        } catch (err) {
          ctx.note(`WARNING data get SelectedItem failed for ${bot.username}: ${String(err && err.message ? err.message : err).slice(0, 160)}`);
        }
      }
      await giveSilkPick(bot1);
      await giveSilkPick(bot2);
      await ensureAlive(bot1, "B248-3 掘削前", true);
      await ensureAlive(bot2, "B248-3 掘削前", true);
      // 浮遊（levitation）は掘削速度を落とし射程外へ上昇させるため付けない。前回実行の残存を念のため解除する。
      await rcon(`effect clear ${BOT1} minecraft:levitation`);
      await rcon(`effect clear ${BOT2} minecraft:levitation`);

      const attemptsBefore = { [uuid1]: attemptCount("SILK", uuid1), [uuid2]: attemptCount("SILK", uuid2) };
      let grantedBot = null;
      let dug = { [BOT1]: 0, [BOT2]: 0 };
      let midChecked = false;

      async function digLoop(bot, wall) {
        let idx = 0;
        let stepsSinceTp = 0;
        let digErrorNotes = 0;
        const cells = [];
        for (let y = wall.y0; y <= wall.y1; y++) {
          for (let z = wall.z0; z <= wall.z1; z++) cells.push([wall.x, y, z]);
        }
        // 足場（AY-1 の強固な石床）を保証し、壁の前に 1 回だけ立つ。壁は地上2段のため落下・浮遊なしで届く。
        await rcon(
          `fill ${wall.x - 2} ${AY - 1} ${wall.z0 - 1} ${wall.x - 1} ${AY - 1} ${wall.z1 + 1} minecraft:stone`
        );
        await safeTp(bot, wall.x - 1.5, AY, wall.z0 + 1.5, "SILK digLoop start");
        // Mineflayer の dig API は MC 26.2（ViaVersion 経由）のエンチャント付き diamond_pickaxe の
        // enchantments コンポーネントを digTime() 内でイテレートできず
        // "enchantments is not iterable" で即死し、block_dig がサーバーへ届かないため、
        // 正規の Minecraft プロトコル block_dig パケット送信で掘る（b187/b150 と同じ方式）。
        // Bot は wall.x - 1.5 から +X 方向を見ているため西面 face: 4。
        async function digBlockByPacket(bot, b) {
          const x = b.position.x;
          const y = b.position.y;
          const z = b.position.z;
          bot._b248DigSeq = ((bot._b248DigSeq || 0) + 1) & 65535;
          try {
            bot.swingArm();
          } catch {
            // ignore
          }
          bot._client.write("block_dig", { status: 0, location: b.position, face: 4, sequence: bot._b248DigSeq });
          // haste 30＋ダイヤツルハシ＋地上 stone は 1-tick インスタブレイクのため最大 250ms 待つ
          for (let waited = 0; waited < 250; waited += 50) {
            await ctx.sleep(50);
            if (!blockAt(bot, x, y, z)) return true;
          }
          bot._b248DigSeq = ((bot._b248DigSeq || 0) + 1) & 65535;
          bot._client.write("block_dig", { status: 2, location: b.position, face: 4, sequence: bot._b248DigSeq });
          for (let waited = 0; waited < 300; waited += 50) {
            await ctx.sleep(50);
            if (!blockAt(bot, x, y, z)) return true;
          }
          return false;
        }
        // 600 ブロック/体（両 Bot 計 1200 ブロックで未発動確率 <1%：(1-0.004096)^1200 ≒ 0.7%）
        while (!grantedBot && dug[bot.username] < 600) {
          // 死亡していたらリスポーン＋再装備（死亡でインベントリを失うため）
          const recovered = await ensureAlive(bot, "SILK digLoop", idx % 25 === 0);
          if (recovered) {
            ctx.note(`SILK digLoop: ${bot.username} recovered from death -> re-give silk picks`);
            await giveSilkPick(bot);
            await rcon(`effect clear ${bot.username} minecraft:levitation`);
            await ensureAlive(bot, "SILK digLoop recovered", true);
            await safeTp(bot, wall.x - 1.5, AY, wall.z0 + 1.5, "SILK digLoop recovered tp");
            stepsSinceTp = 0;
          }
          if (idx >= cells.length) {
            await rcon(`fill ${wall.x} ${wall.y0} ${wall.z0} ${wall.x} ${wall.y1} ${wall.z1} minecraft:stone`);
            await ctx.sleep(200);
            idx = 0;
          }
          const [x, y, z] = cells[idx++];
          // 地上移動：2 ブロックおき、または射程外（distanceTo > 3.5）のときのみ tp する（毎ブロック fill はしない）。
          stepsSinceTp++;
          let distToTarget = Infinity;
          try {
            distToTarget = bot.entity.position.distanceTo(vec(bot, x - 1.5, AY, z + 0.5));
          } catch {
            distToTarget = Infinity;
          }
          if (stepsSinceTp >= 2 || distToTarget > 3.5) {
            await rcon(`tp ${bot.username} ${x - 1.5} ${AY} ${z + 0.5}`);
            await ctx.sleep(80);
            stepsSinceTp = 0;
          }
          const b = blockAt(bot, x, y, z);
          if (!b || b.name === "air") continue;
          try {
            await bot.lookAt(vec(bot, x + 0.5, y + 0.5, z + 0.5), true);
          } catch {
            // ignore
          }
          let dugOk = false;
          let digErr = "";
          try {
            dugOk = await digBlockByPacket(bot, b);
          } catch (err) {
            digErr = String(err && err.message ? err.message : err).slice(0, 200);
          }
          if (!dugOk) {
            if (digErrorNotes < 5) {
              digErrorNotes++;
              const remaining = blockAt(bot, x, y, z);
              const bp = bot.entity && bot.entity.position;
              const botPos = bp ? `${bp.x.toFixed(1)},${bp.y.toFixed(1)},${bp.z.toFixed(1)}` : "unknown";
              ctx.note(
                `SILK digBlockByPacket failed #${digErrorNotes} bot=${bot.username} at=${x},${y},${z} block=${remaining ? remaining.name : "air/null"} botPos=${botPos}${digErr ? ` err=${digErr}` : ""}`
              );
            }
            continue;
          }
          dug[bot.username]++;
          if (dug[bot.username] % 5 === 0) {
            const uuid = bot.username === BOT1 ? uuid1 : uuid2;
            const st = counterStreak(uuid, "SILK");
            if (st === 0) {
              grantedBot = bot;
              return;
            }
          }
        }
      }

      const digPromise = Promise.all([digLoop(bot1, SILK_WALL1), digLoop(bot2, SILK_WALL2)]);
      const midTimer = (async () => {
        await ctx.sleep(45_000);
        if (grantedBot || midChecked) return;
        midChecked = true;
        // 非発動破壊が進んでいること（壁の減少）とカウンタ非進行の両立を確認
        const s1 = counterStreak(uuid1, "SILK");
        const s2 = counterStreak(uuid2, "SILK");
        ctx.note(`SILK mid-check dug=${JSON.stringify(dug)} streaks=${s1}/${s2}`);
        if (dug[BOT1] + dug[BOT2] >= 20 && s1 === 9 && s2 === 9) {
          ctx.note("SILK non-proc breaks did not advance counter (onBreakSilk exclusion ok)");
        }
      })();
      await Promise.race([digPromise, ctx.sleep(330_000).then(() => { grantedBot = grantedBot || "timeout"; })]);
      await midTimer.catch(() => {});

      if (!grantedBot || grantedBot === "timeout") {
        throw new Error(`SILK proc not observed within budget (dug=${JSON.stringify(dug)}); max chance 0.4096%/block at soft 4096. Rerun Gate 3 or rely on unit proof for this route`);
      }
      const gBot = grantedBot;
      const gUuid = gBot.username === BOT1 ? uuid1 : uuid2;
      const otherUuid = gBot.username === BOT1 ? uuid2 : uuid1;
      await ctx.sleep(800);
      const st = counterStreak(gUuid, "SILK");
      const attAfter = attemptCount("SILK", gUuid);
      const attDelta = attAfter - attemptsBefore[gUuid];
      ctx.note(`SILK granted bot=${gBot.username} streak=${st} attemptDelta=${attDelta} dug=${JSON.stringify(dug)}`);
      if (st !== 0) throw new Error(`SILK counter did not reset after grant: streak=${st}`);
      if (attDelta !== 1) throw new Error(`SILK attempt rows delta=${attDelta} (expected exactly 1; duplicate notification must not double-count)`);
      await pityReset(uuid1, "SILK");
      await pityReset(uuid2, "SILK");
      return `SILK grant ok bot=${gBot.username} (attemptDelta=1, dug total=${dug[BOT1] + dug[BOT2]})`;
    }, 420_000);

    // 竿釣りヘルパー：キャスト→咬み検知→巻き上げ（2 回目の activateItem）。
    // 捕獲は巻き上げ後に新規 FISHING attempt 行が増えたことで判定する。
    async function fishOneCatch(bot, uuid, aimX, aimY, aimZ) {
      await ensureAlive(bot, "fishOneCatch", true);
      await rcon(`give ${bot.username} minecraft:fishing_rod 1`);
      await ctx.sleep(300);
      await equipNamed(bot, "fishing_rod", "hand");
      // 咬みまでの時間を短縮する。運エンチャントは付けない（屋内プール luck=0 検証を汚染するため）。
      await rcon(`enchant ${bot.username} minecraft:lure 3`);
      const before = attemptCount("FISHING", uuid);

      function soundNameOf(raw) {
        if (raw == null) return "";
        if (typeof raw === "string") return raw;
        if (typeof raw === "number") {
          try {
            const reg = bot.registry;
            const byId = (reg && (reg.soundsById || reg.sounds)) || null;
            const hit = byId && (Array.isArray(byId) ? byId[raw] : byId[raw]);
            if (hit) return hit.name || "";
          } catch {
            // レジストリ解決失敗時は名前不明として扱う
          }
          return "";
        }
        if (typeof raw === "object") {
          if (typeof raw.name === "string") return raw.name;
          if (raw.sound != null) return soundNameOf(raw.sound);
          try {
            return JSON.stringify(raw).slice(0, 200);
          } catch {
            return "";
          }
        }
        return "";
      }

      function posOf(raw) {
        if (!raw || typeof raw !== "object") return null;
        const p = raw.location && typeof raw.location === "object" ? raw.location : raw;
        if (Number.isFinite(p.x) && Number.isFinite(p.y) && Number.isFinite(p.z)) return p;
        if (Number.isFinite(raw.x) && Number.isFinite(raw.y) && Number.isFinite(raw.z)) return raw;
        return null;
      }

      for (let cast = 0; cast < 6; cast++) {
        const client = bot._client || null;
        let bobber = null;
        let settledY = null;
        let settled = false;
        let biteTrigger = null;

        const dyFromSettled = () =>
          bobber && bobber.position && settledY != null ? (bobber.position.y - settledY).toFixed(3) : "n/a";
        const setBite = (trigger, detail) => {
          if (biteTrigger) return;
          biteTrigger = trigger;
          ctx.note(`fish cast=${cast + 1} bite-trigger=${trigger} ${detail}`);
        };
        const onEntityVelocity = (pkt) => {
          if (!settled || biteTrigger || !bobber || !pkt) return;
          const velY = pkt.velocityY != null ? pkt.velocityY : pkt.velocity && pkt.velocity.y;
          const eid = pkt.entityId != null ? pkt.entityId : pkt.entityID;
          if (eid === bobber.id && velY <= -800) {
            setBite("entity_velocity", `velY=${velY} soundName=n/a dy=${dyFromSettled()}`);
          }
        };
        const noteSplash = (name, pos) => {
          if (!settled || biteTrigger || !bobber) return;
          const s = String(name || "").toLowerCase();
          if (!s.includes("bobber") || !s.includes("splash")) return;
          let soundDy = "n/a";
          if (pos && bobber.position) {
            const dx = pos.x - bobber.position.x;
            const dy = pos.y - bobber.position.y;
            const dz = pos.z - bobber.position.z;
            if (Math.sqrt(dx * dx + dy * dy + dz * dz) > 4) return;
            soundDy = dy.toFixed(3);
          }
          setBite("splash-sound", `velY=n/a soundName=${name} dy=${dyFromSettled()} soundDy=${soundDy}`);
        };
        const onSoundEffectHeard = (...args) => {
          // soundEffectHeard は版により引数順が異なるため、音名と位置を両引数から拾う
          noteSplash(soundNameOf(args[0]) || soundNameOf(args[1]), posOf(args[1]) || posOf(args[0]));
        };
        const onSoundEffect = (pkt) => {
          if (!pkt) return;
          noteSplash(soundNameOf(pkt.sound != null ? pkt.sound : pkt), posOf(pkt));
        };

        if (client && typeof client.on === "function") {
          client.on("entity_velocity", onEntityVelocity);
          client.on("sound_effect", onSoundEffect);
        }
        bot.on("soundEffectHeard", onSoundEffectHeard);
        try {
          await bot.lookAt(vec(bot, aimX, aimY, aimZ), true);
          await ctx.sleep(200);
          const castStartedAt = Date.now();
          bot.activateItem(); // 1 回目：キャスト

          // ボバー出現を最大 3 秒待つ
          const appearDeadline = Date.now() + 3_000;
          while (Date.now() < appearDeadline && !bobber) {
            bobber = findEntities(bot, "fishing_bobber", 24)[0] || null;
            if (!bobber) await ctx.sleep(100);
          }
          ctx.note(
            `fish cast=${cast + 1} bobber=${bobber ? bobber.id : "none"}` +
              (bobber && bobber.position ? ` pos=${bobber.position.x.toFixed(1)},${bobber.position.y.toFixed(1)},${bobber.position.z.toFixed(1)}` : "")
          );
          if (!bobber) continue; // finally でリスナー解除して次キャストへ

          // 着水・安定まで 2 秒待って基準位置を記録する（着水スプラッシュを咬みと誤認しない）
          await ctx.sleep(2_000);
          bobber = bot.entities[bobber.id] || bobber;
          if (!bobber || !bobber.position) {
            ctx.note(`fish cast=${cast + 1} bobber lost before settled`);
            continue;
          }
          settledY = bobber.position.y;
          settled = true;
          ctx.note(
            `fish cast=${cast + 1} settledY=${settledY.toFixed(3)} settledPos=${bobber.position.x.toFixed(3)},${bobber.position.y.toFixed(3)},${bobber.position.z.toFixed(3)}`
          );

          // 咬み検知：50ms ポーリング（Y ドロップ）と上記リスナー（速度急降下／スプラッシュ音）。
          // 静止水の通常の浮き揺れ（±0.12）では誤発火しないよう y-drop 閾値は settledY - 0.20 とする。
          const castDeadline = castStartedAt + 65_000;
          let minDy = 0;
          while (Date.now() < castDeadline && !biteTrigger) {
            const cur = bot.entities[bobber.id];
            if (!cur || !cur.position) break;
            bobber = cur;
            const dy = bobber.position.y - settledY;
            if (dy < minDy) minDy = dy;
            if (bobber.position.y <= settledY - 0.20) {
              setBite("y-drop", `velY=n/a soundName=n/a dy=${(bobber.position.y - settledY).toFixed(3)}`);
              break;
            }
            await ctx.sleep(50);
          }

          if (!biteTrigger) {
            ctx.note(`fish cast=${cast + 1} no bite within 65s settledY=${settledY.toFixed(3)} minDy=${minDy.toFixed(3)}`);
            if (bot.entities[bobber.id]) { bot.activateItem(); await ctx.sleep(600); }
            continue;
          }

          bot.activateItem(); // 2 回目：巻き上げ
          await ctx.sleep(1_200);
          const caught = attemptCount("FISHING", uuid) > before;
          ctx.note(
            `fish cast=${cast + 1} bite=${biteTrigger} settledY=${settledY.toFixed(3)} reeled=true caught=${caught}`
          );
          if (caught) return before;
          // 巻き上げたが未捕獲（取り逃し）：次キャストへ
          continue;
        } finally {
          bot.removeListener("soundEffectHeard", onSoundEffectHeard);
          if (client && typeof client.removeListener === "function") {
            client.removeListener("entity_velocity", onEntityVelocity);
            client.removeListener("sound_effect", onSoundEffect);
          }
        }
      }
      throw new Error(`fishing catch not observed for ${bot.username} (6 casts)`);
    }

    await ctx.step("B248-4 FISHING 竿: 開水域と屋内閉水域（基礎率残存・上限50統一）の独立証拠", async () => {
      await rcon(`clear ${BOT1}`);
      // 開水域：カウンタ 49（任意の閾値 12..50 で次回適格捕獲が天井到達）
      await pitySet(uuid1, "FISHING", 49);
      await rcon(`tp ${BOT1} ${OPEN_POOL.x0 - 0.5} ${AY + 2} ${AZ + 13.5} -90 25`);
      await ctx.sleep(500);
      await fishOneCatch(bot1, uuid1, OPEN_POOL.x0 + 4.5, AY + 1.0, AZ + 13.5);
      await ctx.sleep(800);
      let row = latestAttempt("FISHING", uuid1);
      let cur = await pityGet(uuid1);
      ctx.note(`open-water rod attempt=${JSON.stringify(row)?.slice(0, 400)} counter=${JSON.stringify(cur.FISHING)}`);
      if (cur.FISHING[0] !== 0) throw new Error(`open-water fishing pity did not grant/reset: ${JSON.stringify(cur.FISHING)}`);

      // 屋内閉水域プール：luck=0 で閾値 50（基礎率 2.0% は残るため適格カウントされる）
      await pitySet(uuid1, "FISHING", 49);
      for (const mob of ["zombie", "skeleton", "creeper", "spider", "cave_spider", "witch", "drowned", "slime"]) {
        await rcon(`execute positioned ${INDOOR_POOL.x0 + 4} ${AY + 1} ${AZ + 13} run tp @e[type=minecraft:${mob},distance=..16] 0 -200 0`);
      }
      await rcon(`tp ${BOT1} ${INDOOR_POOL.x0 - 0.5} ${AY + 2} ${AZ + 13.5} -90 25`);
      await ctx.sleep(500);
      await fishOneCatch(bot1, uuid1, INDOOR_POOL.x0 + 4.5, AY + 1.0, AZ + 13.5);
      await ctx.sleep(800);
      row = latestAttempt("FISHING", uuid1);
      const thr = row ? rowVal(row, ["threshold_applied", "applied_threshold", "threshold", "pity_threshold", "threshold_at_attempt"]) : undefined;
      cur = await pityGet(uuid1);
      ctx.note(`indoor rod attempt=${JSON.stringify(row)?.slice(0, 400)} counter=${JSON.stringify(cur.FISHING)}`);
      if (cur.FISHING[0] !== 0) throw new Error(`indoor closed-water fishing did not grant at 50: ${JSON.stringify(cur.FISHING)}`);
      if (thr !== undefined && Number(thr) !== 50) {
        throw new Error(`indoor closed-water threshold expected 50 (luck=0), got ${thr}`);
      }
      return `rod open-water grant ok; indoor closed-water grant at threshold=${thr ?? "n/a(col)"} ok`;
    }, 540_000);

    await ctx.step("B248-5 FISHING 投網: 開水域/屋内閉水域プールの負対照（cast-net-enabled 依存）", async () => {
      const cfg = readGachaConfig();
      const castNetEnabled = pitySectionFlag(cfg, "fishing", "cast-net-enabled");
      // Paper getConfig() はキー欠落時に JAR 同梱既定値（cast-net-enabled: true）を返すため、
      // 未記載（null）は true として扱い、OFF 負対照は false 明示時のみとする。
      const effectiveCastNetEnabled = castNetEnabled === null ? true : castNetEnabled;
      ctx.note(`config drop-pity.fishing.cast-net-enabled=${castNetEnabled} effective=${effectiveCastNetEnabled}`);
      await rcon(`clear ${BOT2}`);
      await rcon(`tp ${BOT2} ${OPEN_POOL.x0 - 0.5} ${AY + 2} ${AZ + 13.5} -90 25`);
      await ctx.sleep(400);
      await bot2.lookAt(vec(bot2, OPEN_POOL.x0 + 5.5, AY + 1.0, AZ + 13.5), true);
      await ctx.sleep(300);

      async function tryCastNet(bot) {
        const uuid = bot.username === BOT1 ? uuid1 : uuid2;
        const beforeCount = attemptCount("FISHING", uuid);
        const joinOut = await chatCollect(bot, "/jobs join fisherman", 3_000).catch((e) => String(e));
        ctx.note(`jobs join (${bot.username}): ${joinOut.slice(0, 160)}`);
        // 明示職発動のみ（JobSkillCommand の use <職>）。素打ちは空返答で、短縮形は
        // 別職（Crafter の応急）を発動しうるため使わない。未解放・別理由で失敗した場合は
        // フォールバックせず castOut をそのまま返して原因が見えるようにする。
        // 投網は1キャスト最大8尾を連続判定するため、実行直前の最大 rowid を控え新規行だけを検証する。
        const beforeMaxRowid = Number(
          ledgerQuery("SELECT COALESCE(MAX(rowid), 0) AS m FROM drop_attempts WHERE player_uuid = ? AND source_id = 'FISHING'", [uuid])[0]?.m ?? 0
        );
        const castOut = await chatCollect(bot, "/jobskill use Fisherman", 6_000).catch((e) => String(e));
        ctx.note(`jobskill use Fisherman cast (${bot.username}): ${castOut.slice(0, 200)}`);
        const cast = /投網/.test(castOut) && !/水が足りない/.test(castOut);
        if (/水が足りない/.test(castOut)) {
          ctx.note(`jobskill use Fisherman water insufficient (${bot.username}): ${castOut.slice(0, 200)}`);
        }
        return { cast, beforeCount, beforeMaxRowid, castOut };
      }

      function castNetRowsSince(uuid, beforeMaxRowid) {
        const rows = ledgerQuery(
          "SELECT * FROM drop_attempts WHERE player_uuid = ? AND source_id = 'FISHING' AND rowid > ? ORDER BY rowid ASC",
          [uuid, beforeMaxRowid ?? 0]
        );
        return rows.filter((r) => String(rowVal(r, ["sub_source"]) ?? "") === "CAST_NET");
      }

      function isCastNetHitRow(r) {
        const outcome = String(rowVal(r, ["outcome_category"]) ?? "");
        // 自然当選で先にリセットされた場合は NATURAL_HIT となるため天井ヒットと併せて受ける。
        return Number(rowVal(r, ["pity_triggered"])) === 1 || outcome === "PITY_HIT" || outcome === "NATURAL_HIT";
      }

      if (!effectiveCastNetEnabled) {
        // OFF 負対照：投網できても天井カウンタは一切進まないこと
        await pitySet(uuid2, "FISHING", 5);
        const res = await tryCastNet(bot2);
        await ctx.sleep(1_500);
        const cur = await pityGet(uuid2);
        if (cur.FISHING[0] !== 5) {
          throw new Error(`cast-net OFF negative failed: counter moved ${JSON.stringify(cur.FISHING)} (cast=${res.cast})`);
        }
        await pityReset(uuid2, "FISHING");
        return `cast-net OFF (enabled=${castNetEnabled}): castAttempt=${res.cast}, counter stayed 5 (rod route already proven)`;
      }

      // enabled：bot2 で開水域投網（6..49 の閾値でも 49 セットで次回適格が到達）
      // 投網は最大8尾を連続判定し、天井リセット後に残尾が外れればカウンタは 0 でなく進むため、
      // 旧 `cur.FISHING[0] !== 0` 判定は使わず新規 CAST_NET 行とリセット後の前進量で検証する。
      await pitySet(uuid2, "FISHING", 49);
      const openRes = await tryCastNet(bot2);
      if (!openRes.cast) throw new Error(`cast-net (open) did not fire; chat=${openRes.castOut.slice(0, 200)}`);
      await ctx.sleep(1_500);
      const castNetRows = castNetRowsSince(uuid2, openRes.beforeMaxRowid);
      const hitRow = castNetRows.find(isCastNetHitRow);
      let cur = await pityGet(uuid2);
      ctx.note(`open cast-net newCAST_NET=${castNetRows.length} hit=${JSON.stringify(hitRow)?.slice(0, 300) ?? "none"} counter=${JSON.stringify(cur.FISHING)}`);
      if (castNetRows.length < 1) throw new Error(`open-water cast-net produced no CAST_NET rows: ${JSON.stringify(cur.FISHING)}`);
      if (!hitRow) {
        throw new Error(`open-water cast-net pity did not hit (pity_triggered/PITY_HIT/NATURAL_HIT): rows=${JSON.stringify(castNetRows).slice(0, 400)} counter=${JSON.stringify(cur.FISHING)}`);
      }
      if (!(cur.FISHING[0] < 49 && cur.FISHING[0] < castNetRows.length)) {
        throw new Error(`open-water cast-net counter not reset-then-advanced (<49 and <CAST_NET rows): ${JSON.stringify(cur.FISHING)} castNetRows=${castNetRows.length}`);
      }

      // bot1 で屋内閉水域プール投網（負対照：openWater=false → luck=0 → 閾値 50）
      await pitySet(uuid1, "FISHING", 49);
      await rcon(`tp ${BOT1} ${INDOOR_POOL.x0 - 0.5} ${AY + 2} ${AZ + 13.5} -90 25`);
      await ctx.sleep(400);
      await bot1.lookAt(vec(bot1, INDOOR_POOL.x0 + 5.5, AY + 1.0, AZ + 13.5), true);
      await ctx.sleep(300);
      const indoorRes = await tryCastNet(bot1);
      if (!indoorRes.cast) throw new Error(`cast-net (indoor) did not fire; chat=${indoorRes.castOut.slice(0, 200)}`);
      await ctx.sleep(1_500);
      const indoorCastNetRows = castNetRowsSince(uuid1, indoorRes.beforeMaxRowid);
      const indoorHitRow = indoorCastNetRows.find(isCastNetHitRow);
      cur = await pityGet(uuid1);
      ctx.note(`indoor cast-net newCAST_NET=${indoorCastNetRows.length} hit=${JSON.stringify(indoorHitRow)?.slice(0, 300) ?? "none"} counter=${JSON.stringify(cur.FISHING)}`);
      if (indoorCastNetRows.length < 1) throw new Error(`indoor cast-net produced no CAST_NET rows: ${JSON.stringify(cur.FISHING)}`);
      if (!indoorHitRow) {
        throw new Error(`indoor cast-net pity did not hit (pity_triggered/PITY_HIT/NATURAL_HIT): rows=${JSON.stringify(indoorCastNetRows).slice(0, 400)} counter=${JSON.stringify(cur.FISHING)}`);
      }
      if (!(cur.FISHING[0] < 49 && cur.FISHING[0] < indoorCastNetRows.length)) {
        throw new Error(`indoor cast-net counter not reset-then-advanced (<49 and <CAST_NET rows): ${JSON.stringify(cur.FISHING)} castNetRows=${indoorCastNetRows.length}`);
      }
      for (const r of indoorCastNetRows) {
        const thr = rowVal(r, ["threshold_applied", "applied_threshold", "threshold", "pity_threshold", "threshold_at_attempt"]);
        if (thr !== undefined && Number(thr) !== 50) {
          throw new Error(`indoor cast-net threshold expected 50, got ${thr}: row=${JSON.stringify(r).slice(0, 300)}`);
        }
      }
      return `cast-net open grant ok; indoor pool negative-control threshold=50 ok`;
    }, 420_000);

    await ctx.step("B248-6 CRAZY_MOB: 通常モブ非進行＋イカれモブ10体目確定（タグ付き個体）", async () => {
      // 近傍の既存ゾンビ（イカれの群れ等）を掴まないよう、開始時に待機位置へ寄せ非殺傷で退避する
      await safeTp(bot1, AX + 1.5, AY + 1, AZ + 13.5, "B248-6 start");
      await rcon(`execute at ${BOT1} run tp @e[type=minecraft:zombie,distance=..40] 0 -200 0`);
      await ctx.sleep(300);
      await rcon(`effect give ${BOT1} minecraft:resistance 900 4 true`);
      await rcon(`give ${BOT1} minecraft:diamond_sword 1`);
      await ctx.sleep(300);
      await equipNamed(bot1, "diamond_sword", "hand");
      await rcon(`enchant ${BOT1} minecraft:sharpness 5`);
      await rcon(`clear ${BOT1}`);
      await equipNamed(bot1, "diamond_sword", "hand").catch(async () => {
        await rcon(`give ${BOT1} minecraft:diamond_sword 1`);
        await ctx.sleep(300);
        await equipNamed(bot1, "diamond_sword", "hand");
      });
      await rcon(`enchant ${BOT1} minecraft:sharpness 5`);

      async function summonNormalZombie() {
        await rcon(`summon minecraft:zombie ${AX + 3.5} ${AY + 1} ${AZ + 13.5} {Tags:["b248_normal_z"]}`);
        await rcon(`tag @e[tag=b248_normal_z] remove fugu_crazy_mob`);
        await ctx.sleep(900);
        await waitUntil("summoned zombie visible", () => findEntities(bot1, "zombie", 20).length > 0, 10_000);
        return findEntities(bot1, "zombie", 20)[0];
      }

      async function summonCrazyZombie() {
        await rcon(`summon minecraft:zombie ${AX + 3.5} ${AY + 1} ${AZ + 13.5} {Tags:["b248_crazy_z","fugu_crazy_mob"]}`);
        await rcon(`tag @e[tag=b248_crazy_z] add fugu_crazy_mob`);
        await ctx.sleep(900);
        await waitUntil("summoned zombie visible", () => findEntities(bot1, "zombie", 20).length > 0, 10_000);
        return findEntities(bot1, "zombie", 20)[0];
      }

      // 通常（タグなし）ゾンビ討伐ではカウンタが進まないこと
      await pitySet(uuid1, "CRAZY_MOB", 0);
      await safeTp(bot1, AX + 1.5, AY + 1, AZ + 13.5, "B248-6 normal zombie before summon");
      await rcon(`execute at ${BOT1} run tp @e[type=minecraft:zombie,distance=..40] 0 -200 0`);
      await ctx.sleep(300);
      const z0 = await summonNormalZombie();
      await attackUntilDead(bot1, z0, 40_000);
      await ctx.sleep(600);
      let cur = await pityGet(uuid1);
      if (cur.CRAZY_MOB[0] !== 0) throw new Error(`normal zombie advanced CRAZY_MOB: ${JSON.stringify(cur.CRAZY_MOB)}`);

      // イカれタグ付きゾンビ：9 セットで次回討伐が天井到達
      await pitySet(uuid1, "CRAZY_MOB", 9);
      await safeTp(bot1, AX + 1.5, AY + 1, AZ + 13.5, "B248-6 crazy zombie before summon");
      await rcon(`execute at ${BOT1} run tp @e[type=minecraft:zombie,distance=..40] 0 -200 0`);
      await ctx.sleep(300);
      const z1 = await summonCrazyZombie();
      await rcon(`tp ${BOT1} ${z1.position.x.toFixed(2)} ${(z1.position.y + 0.2).toFixed(2)} ${z1.position.z.toFixed(2)}`);
      await ctx.sleep(500);
      const papersBefore = countItem(bot1, "paper");
      await attackUntilDead(bot1, z1, 45_000);
      await ctx.sleep(1_200);
      cur = await pityGet(uuid1);
      const row = latestAttempt("CRAZY_MOB", uuid1);
      ctx.note(`crazy kill attempt=${JSON.stringify(row)?.slice(0, 400)} papers ${papersBefore}->${countItem(bot1, "paper")}`);
      if (cur.CRAZY_MOB[0] !== 0) throw new Error(`CRAZY_MOB pity did not grant/reset: ${JSON.stringify(cur.CRAZY_MOB)}`);
      return "normal-zombie negative ok; tagged crazy-mob 10th grant ok";
    }, 300_000);

    await ctx.step("B248-7 SLOT: 適格35回転目3枚確定＋SlotLuck非進行＋最低賭け金拒否", async () => {
      await rcon(`fugujobs grant ${BOT1} 10000`);
      await rcon(`clear ${BOT1}`);
      await ctx.sleep(400);

      async function slotSpinAndWait(bot, uuid, stake, timeoutMs = 45_000) {
        const beforeRows = (() => {
          try {
            return ledgerQuery("SELECT COUNT(*) AS c FROM slot_spins WHERE player_uuid = ?", [uuid])[0].c;
          } catch {
            return 0;
          }
        })();
        await pause(bot);
        const heard = ctx.bots.waitMessage(
          bot,
          (l) => {
            const s = strip(l);
            return /スロット|当た|はずれ|利確|精算|失敗|拒否|最低|上限/.test(s);
          },
          timeoutMs
        ).catch((e) => `chat-timeout:${e.message}`);
        bot.chat(`/slot ${stake}`);
        const chatLine = strip(await heard).slice(0, 200);
        const deadline = Date.now() + timeoutMs;
        let row = null;
        while (Date.now() < deadline) {
          const rows = ledgerQuery(
            "SELECT * FROM slot_spins WHERE player_uuid = ? ORDER BY rowid DESC LIMIT 1",
            [uuid]
          );
          if (rows.length) {
            const cnt = Number(ledgerQuery("SELECT COUNT(*) AS c FROM slot_spins WHERE player_uuid = ?", [uuid])[0].c);
            if (cnt > Number(beforeRows)) { row = rows[0]; break; }
          }
          await ctx.sleep(600);
        }
        if (!row) throw new Error(`slot spin row not created (chat=${chatLine})`);
        // stats_recorded=1（脚4b確定）待ち
        await waitUntil("slot stats_recorded=1", () => {
          const r2 = ledgerQuery("SELECT * FROM slot_spins WHERE player_uuid = ? ORDER BY rowid DESC LIMIT 1", [uuid]);
          const v = r2.length ? rowVal(r2[0], ["stats_recorded"]) : undefined;
          return v !== undefined && Number(v) === 1;
        }, 30_000);
        const finalRows = ledgerQuery("SELECT * FROM slot_spins WHERE player_uuid = ? ORDER BY rowid DESC LIMIT 1", [uuid]);
        return { row: finalRows[0], chatLine };
      }

      // 最低賭け金未満は拒否され天井が進まないこと
      await pitySet(uuid1, "SLOT", 10);
      const lowOut = await chatCollect(bot1, "/slot 1.00", 5_000);
      ctx.note(`slot low stake: ${lowOut.slice(0, 200)}`);
      if (!/最低|100\.00|拒否/.test(lowOut)) throw new Error(`low stake was not refused as expected: ${lowOut.slice(0, 200)}`);
      let cur = await pityGet(uuid1);
      if (cur.SLOT[0] !== 10) throw new Error(`refused spin advanced SLOT pity: ${JSON.stringify(cur.SLOT)}`);

      // SlotLuck モード：天井カウンタ非進行・天井券0（凍結なし）
      luckOn = true;
      const luckSetOut = await rcon("slot luck apple");
      ctx.note(`slot luck on: ${String(luckSetOut ?? "").slice(0, 160)}`);
      if (/必要|エラー|Unknown/.test(String(luckSetOut ?? ""))) throw new Error(`slot luck apple via rcon failed: ${String(luckSetOut ?? "").slice(0, 200)}`);
      const luckSpin = await slotSpinAndWait(bot1, uuid1, "100.00");
      const luckEligible = rowVal(luckSpin.row, ["ticket_eligible", "ticketEligible"]);
      cur = await pityGet(uuid1);
      ctx.note(`luck spin row=${JSON.stringify(luckSpin.row)?.slice(0, 400)} counter=${JSON.stringify(cur.SLOT)}`);
      if (cur.SLOT[0] !== 10) throw new Error(`SlotLuck spin advanced pity counter: ${JSON.stringify(cur.SLOT)}`);
      if (luckEligible !== undefined && Number(luckEligible) !== 0) {
        throw new Error(`SlotLuck spin ticket_eligible expected 0, got ${luckEligible}`);
      }
      const luckOffOut = await rcon("slot luck off");
      luckOn = false;
      ctx.note(`slot luck off: ${String(luckOffOut ?? "").slice(0, 120)}`);

      // 適格 35 回目：34 セット→次回適格スピンで3枚確定（通常未当選時は0枚のはずが天井で3枚）
      await pitySet(uuid1, "SLOT", 34);
      await rcon(`clear ${BOT1}`);
      await ctx.sleep(400);
      const spin = await slotSpinAndWait(bot1, uuid1, "100.00");
      await ctx.sleep(1_500);
      const ticketCount = rowVal(spin.row, ["ticket_count_to_grant", "ticket_count", "tickets_to_grant"]);
      const eligible = rowVal(spin.row, ["ticket_eligible"]);
      const stats = rowVal(spin.row, ["stats_recorded"]);
      cur = await pityGet(uuid1);
      const papers = countItem(bot1, "paper");
      let entRows = [];
      try {
        entRows = ledgerQuery(
          "SELECT * FROM delivery_entitlements WHERE player_uuid = ? ORDER BY rowid DESC LIMIT 5",
          [uuid1]
        );
      } catch {
        entRows = [];
      }
      ctx.note(
        `pity spin row=${JSON.stringify(spin.row)?.slice(0, 500)} counter=${JSON.stringify(cur.SLOT)} papers=${papers} ents=${JSON.stringify(entRows).slice(0, 300)}`
      );
      if (eligible !== undefined && Number(eligible) !== 1) throw new Error(`pity spin ticket_eligible expected 1, got ${eligible}`);
      if (stats !== undefined && Number(stats) !== 1) throw new Error(`pity spin stats_recorded expected 1, got ${stats}`);
      if (ticketCount !== undefined && Number(ticketCount) !== 3) {
        throw new Error(`pity spin ticket_count_to_grant expected 3, got ${ticketCount}`);
      }
      if (cur.SLOT[0] !== 0) throw new Error(`SLOT pity did not reset after 35th eligible spin: ${JSON.stringify(cur.SLOT)}`);
      const entHas3 = entRows.some((r) => Number(rowVal(r, ["expected_qty"]) ?? -1) === 3);
      if (papers !== 3 && !entHas3) {
        throw new Error(`SLOT pity tickets not delivered (papers=${papers}, entitlement3=${entHas3})`);
      }
      return `SlotLuck/min-stake negatives ok; eligible 35th spin granted 3 (papers=${papers} ent3=${entHas3})`;
    }, 420_000);

    await ctx.step("B248-8 P0 B222-D011: ホッパー正対照→SlotFx発火で吸引0・地面Item0・表示残存0", async () => {
      await rcon(`clear ${BOT1}`);
      await ctx.sleep(400);
      // 正対照：通常紙はホッパーに吸引される（数え方自体の証明）
      await rcon(`setblock ${HOPPER.x} ${HOPPER.y} ${HOPPER.z} minecraft:air`);
      await rcon(`setblock ${HOPPER.x} ${HOPPER.y} ${HOPPER.z} minecraft:hopper`);
      await rcon(`setblock ${HOPPER.x} ${HOPPER.y + 1} ${HOPPER.z} minecraft:air`);
      await rcon(`tp ${BOT1} ${HOPPER.x + 0.5} ${HOPPER.y + 1} ${HOPPER.z + 3.5}`);
      await ctx.sleep(400);
      await rcon(`summon minecraft:item ${HOPPER.x + 0.5} ${HOPPER.y + 1.2} ${HOPPER.z + 0.5} {Item:{id:"minecraft:paper",count:1}}`);
      await ctx.sleep(2_500);
      async function hopperPaperCount() {
        function isHopperLikeWindow(w) {
          const n = (w?.slots || []).length;
          return n >= 5 && n < 63;
        }
        // 前段の /slot 等で開いた GUI（SlotReelGui 等）が残っていると、その窓を
        // ホッパー窓と誤認して paper 数 0 と誤判定するため、先頭で確実に閉じる。
        async function closeAnyWindow() {
          if (bot1.currentWindow) {
            bot1.closeWindow(bot1.currentWindow);
            await ctx.sleep(300);
            if (bot1.currentWindow) {
              await waitUntil("existing window closed", () => !bot1.currentWindow, 3_000);
            }
          }
        }
        let openedWin = null;
        for (let attempt = 1; attempt <= 3 && !openedWin; attempt++) {
          await closeAnyWindow();
          await rcon(`tp ${BOT1} ${HOPPER.x + 0.5} ${HOPPER.y + 1} ${HOPPER.z + 1.5}`);
          await ctx.sleep(400);
          if ((bot1.entity?.position?.y ?? HOPPER.y + 1) < HOPPER.y - 0.5) {
            await rcon(`fill ${HOPPER.x - 1} ${AY - 1} ${HOPPER.z - 1} ${HOPPER.x + 1} ${AY - 1} ${HOPPER.z + 1} minecraft:stone`);
            await rcon(`tp ${BOT1} ${HOPPER.x + 0.5} ${HOPPER.y + 1} ${HOPPER.z + 1.5}`);
            await ctx.sleep(400);
          }
          const hb = blockAt(bot1, HOPPER.x, HOPPER.y, HOPPER.z);
          if (!hb) throw new Error("hopper block missing");
          await bot1.lookAt(hb.position.offset(0.5, 0.5, 0.5), true);
          // activateBlock の前に windowOpen を仕掛け、閉じた状態から新たに開いた窓だけを読む。
          // 非ホッパー窓（SlotReelGui 等の遅延/残存オープン）は閉じてリスナーを残したまま待機を続ける。
          const openedWinP = new Promise((resolve, reject) => {
            const timer = setTimeout(() => {
              bot1.removeListener("windowOpen", onOpen);
              reject(new Error("hopper window did not open (windowOpen timeout)"));
            }, 2_500);
            function onOpen(win) {
              if (isHopperLikeWindow(win)) {
                clearTimeout(timer);
                bot1.removeListener("windowOpen", onOpen);
                resolve(win);
              } else {
                try { bot1.closeWindow(win); } catch {}
              }
            }
            bot1.on("windowOpen", onOpen);
          });
          openedWinP.catch(() => {});
          try {
            await bot1.activateBlock(hb);
            openedWin = await openedWinP;
          } catch {
            openedWin = null;
          }
        }
        if (!openedWin) {
          throw new Error(`hopper window did not open after 3 attempts (botPos=${JSON.stringify(bot1.entity?.position)} held=${bot1.heldItem?.name || "none"} curWin=${bot1.currentWindow?.type || "none"})`);
        }
        await ctx.sleep(400);
        const win = bot1.currentWindow || openedWin;
        if (!win) throw new Error("hopper window closed immediately after open");
        // ホッパー窓は上 5 スロット＋所持品で 41 スロット相当。チェスト GUI（63〜）を掴んだら誤認として落とす。
        if (!isHopperLikeWindow(win)) {
          const slotLen = (win.slots || []).length;
          let winTitle = "";
          try {
            winTitle = strip(JSON.stringify(win.title ?? ""));
          } catch {
            winTitle = String(win.title ?? "");
          }
          bot1.closeWindow(win);
          throw new Error(`opened window is not hopper-like: slots.length=${slotLen} title=${winTitle.slice(0, 120)}`);
        }
        const cnt = (win.slots || []).slice(0, 5).filter((s) => s && s.name === "paper").reduce((a, s) => a + s.count, 0);
        bot1.closeWindow(win);
        await ctx.sleep(300);
        return cnt;
      }
      const positive = await hopperPaperCount();
      if (positive !== 1) {
        const diag = await rcon(`data get block ${HOPPER.x} ${HOPPER.y} ${HOPPER.z} Items`);
        throw new Error(`hopper positive control failed: expected 1 paper sucked, got ${positive} (Items=${String(diag ?? "")})`);
      }

      // 前ステップ（投網・モブ討伐）で落ちた地面アイテムが測定範囲に残っていると誤検知するため、発火前に掃除する。
      // 野良モブが検証中に討伐され蜘蛛の糸等のドロップが混入しないよう、周辺モブも非殺傷で退避する。
      await rcon("time set day");
      for (const type of ["zombie", "skeleton", "creeper", "spider", "cave_spider", "witch", "slime"]) {
        await rcon(`execute positioned ${HOPPER.x} ${HOPPER.y} ${HOPPER.z} run tp @e[type=minecraft:${type},distance=..32] 0 -200 0`);
      }
      await rcon(`kill @e[type=minecraft:item,x=${HOPPER.x - 4},y=${HOPPER.y - 2},z=${HOPPER.z - 4},dx=14,dy=10,dz=14]`);
      await ctx.sleep(300);
      // SlotFx 発火（luck apple 強制当選→rainGold 経路）でも実物は一切生じないこと
      await rcon(`fugujobs grant ${BOT1} 10000`);
      await rcon(`tp ${BOT1} ${HOPPER.x - 0.5} ${HOPPER.y + 1} ${HOPPER.z + 0.5}`);
      await ctx.sleep(400);
      luckOn = true;
      const luckSetOut8 = await rcon("slot luck apple");
      ctx.note(`slot luck on (B248-8): ${String(luckSetOut8 ?? "").slice(0, 160)}`);
      if (/必要|エラー|Unknown/.test(String(luckSetOut8 ?? ""))) throw new Error(`slot luck apple via rcon failed: ${String(luckSetOut8 ?? "").slice(0, 200)}`);
      await pause(bot1);
      const heardFx = ctx.bots
        .waitMessage(bot1, (l) => /当た|利確|精算|リンゴ|配当/.test(strip(l)), 45_000)
        .catch((e) => `timeout:${e.message}`);
      bot1.chat("/slot 100.00");
      const fxChat = strip(await heardFx).slice(0, 160);
      await ctx.sleep(2_000);
      const luckOffOut8 = await rcon("slot luck off");
      ctx.note(`slot luck off (B248-8): ${String(luckOffOut8 ?? "").slice(0, 120)}`);
      luckOn = false;
      const groundItems = await entityCountAt(
        `@e[type=minecraft:item,x=${HOPPER.x},y=${HOPPER.y},z=${HOPPER.z},dx=6,dy=4,dz=6]`
      );
      if (groundItems !== 0) {
        const groundDiag = await rcon(`data get entity @e[type=minecraft:item,x=${HOPPER.x},y=${HOPPER.y},z=${HOPPER.z},dx=6,dy=4,dz=6,limit=1] Item`);
        throw new Error(`SlotFx left physical items on ground: ${groundItems} (chat=${fxChat}, item=${String(groundDiag ?? "").slice(0, 200)})`);
      }
      await ctx.sleep(3_200); // 45 tick (2.25s) 超過後の残存確認
      const displays = await entityCountAt(
        `@e[type=minecraft:item_display,x=${HOPPER.x},y=${HOPPER.y},z=${HOPPER.z},dx=6,dy=4,dz=6]`
      );
      if (displays !== 0) throw new Error(`SlotFx displays remained after expiry: ${displays}`);
      const after = await hopperPaperCount();
      if (after !== 1) {
        const diagAfter = await rcon(`data get block ${HOPPER.x} ${HOPPER.y} ${HOPPER.z} Items`);
        throw new Error(
          `hopper count changed by SlotFx: expected still 1, got ${after} (fx must be non-item) (Items=${String(diagAfter ?? "")})`
        );
      }
      return `hopper positive=1 sucked; after SlotFx groundItems=0 displays=0 hopperStill=1`;
    }, 300_000);

    await ctx.step("B248-9 P0 B222-D014: 拾得非複製（固有素材/XP独立発生）＋年齢分岐負対照（幼体）", async () => {
      await ensureAlive(bot1, "B248-9 開始", true);
      await ensureAlive(bot2, "B248-9 開始", true);
      // 密閉暗室なので夜は不要。昼を維持すると地上側の敵対湧きを抑え、暗室側へ集中させやすい。
      await rcon("time set day");
      await rcon(`effect give ${BOT1} minecraft:resistance 900 4 true`);
      await rcon(`give ${BOT1} minecraft:diamond_sword 1`);
      await ctx.sleep(300);
      await equipNamed(bot1, "diamond_sword", "hand");
      await rcon(`enchant ${BOT1} minecraft:looting 3`);
      await rcon(`clear ${BOT1}`);
      await rcon(`give ${BOT1} minecraft:diamond_sword 1`);
      await ctx.sleep(300);
      await equipNamed(bot1, "diamond_sword", "hand");
      await rcon(`enchant ${BOT1} minecraft:looting 3`);
      await rcon(`gamemode survival ${BOT1}`);
      await rcon(`difficulty normal`);

      const roomIn = async () => {
        await rcon(
          `tp ${BOT1} ${(DARK_ROOM.x0 + DARK_ROOM.x1) / 2} ${DARK_ROOM.floorY + 1} ${(DARK_ROOM.z0 + DARK_ROOM.z1) / 2}`
        );
        await ctx.sleep(500);
      };

      async function waitNaturalZombie(timeoutMs = 90_000) {
        // 自然スポーン（NATURAL）のまま待つ。暗室内に bot が居ると 24 ブロック制限で湧かないため、
        // 冒頭で bot1/bot2 の両方を暗室屋根の真上（床から 32 ブロック）の待機地点へ退避させる。
        const waitX = DARK_ROOM_WAIT.x;
        const waitY = DARK_ROOM_WAIT.y;
        const waitZ = DARK_ROOM_WAIT.z;
        async function moveBotsToWaitPoint() {
          await ensureAlive(bot1, "B248-9 waitNaturalZombie 待機tp前", true);
          await ensureAlive(bot2, "B248-9 waitNaturalZombie 待機tp前", true);
          // 待機足場を再確保してから載せる（落下死防止）。safeTp も足元を石で埋める。
          await rcon(
            `fill ${waitX - 1} ${waitY - 1} ${waitZ - 1} ${waitX + 1} ${waitY - 1} ${waitZ + 1} minecraft:stone`
          );
          await safeTp(bot1, waitX + 0.5, waitY, waitZ + 0.5, "B248-9 natural zombie wait");
          await safeTp(bot2, waitX + 1.5, waitY, waitZ + 0.5, "B248-9 natural zombie wait");
          ctx.note(
            `natural zombie wait point: bot1=${waitX + 0.5},${waitY},${waitZ + 0.5} bot2=${waitX + 1.5},${waitY},${waitZ + 0.5} (above dark room roof: floorY=${DARK_ROOM.floorY} topY=${DARK_ROOM.topY}, waitY=topY+28, 32 blocks above floor)`
          );
        }
        // 暗室の NATURAL スポーン自体は汚染しない。他敵対モブと暗室下の地下ゾンビだけを
        // 非殺傷で遠方へ退避し、mobcap の占有（地下洞窟・暗室内の他モブ）を解く。
        // 暗室内ゾンビ（y=DARK_ROOM.floorY 以上）は地下ゾンビの y 上限から外れるため対象外。
        async function clearAmbientMobCap() {
          for (const type of ["skeleton", "creeper", "spider", "cave_spider", "witch", "enderman", "drowned", "slime"]) {
            await rcon(`execute at ${BOT1} run tp @e[type=minecraft:${type},distance=..128] 0 -200 0`);
          }
          await rcon(
            `execute at ${BOT1} run tp @e[type=minecraft:zombie,x=${waitX - 128},y=-64,z=${waitZ - 128},dx=256,dy=${DARK_ROOM.floorY - 3 - (-64)},dz=256] 0 -200 0`
          );
        }
        await moveBotsToWaitPoint();
        await clearAmbientMobCap();
        const deadline = Date.now() + timeoutMs;
        let lastAmbientClearAt = Date.now();
        while (Date.now() < deadline) {
          if (Date.now() - lastAmbientClearAt >= 10_000) {
            await clearAmbientMobCap();
            lastAmbientClearAt = Date.now();
          }
          const out = await rcon(
            `execute if entity @e[type=minecraft:zombie,x=${DARK_ROOM.x0},y=${DARK_ROOM.floorY},z=${DARK_ROOM.z0},dx=${DARK_ROOM.x1 - DARK_ROOM.x0},dy=${DARK_ROOM.topY - DARK_ROOM.floorY},dz=${DARK_ROOM.z1 - DARK_ROOM.z0}]`
          );
          const spawned = /Test passed/.test(out) || parseCount(out) > 0;
          if (spawned) {
            ctx.note(`natural zombie spawn detected in dark room: ${out.slice(0, 200)}`);
            await roomIn();
            await ctx.sleep(600);
            const zs = findEntities(bot1, "zombie", 40);
            const adult = zs.find((z) => (z.height || 1.9) > 1.5) || zs[0];
            if (adult) {
              ctx.note(
                `natural zombie found: id=${adult.id} pos=${adult.position.x.toFixed(1)},${adult.position.y.toFixed(1)},${adult.position.z.toFixed(1)} height=${adult.height}`
              );
              return adult;
            }
            // 湧いたが bot1 から見えなかった場合は待機地点へ戻して再ポーリングする
            ctx.note("natural zombie spawned (RCON) but not visible from bot1 after roomIn; re-waiting at wait point");
            await moveBotsToWaitPoint();
          }
          await ctx.sleep(1_500);
        }
        throw new Error("natural zombie did not spawn in dark room");
      }

      // (a) 正対照：自然成体ゾンビ討伐で固有素材＋XPが独立発生する
      // バニラ仕様では Looting 3 でも 1 体あたり腐肉 0 個の確率が 8.3% あるため最大 3 体まで討伐する
      const xpBeforeA = await xpTotal(BOT1);
      let fleshA = 0;
      let xpAfterA = xpBeforeA;
      let killedA = 0;
      for (let attemptA = 0; attemptA < 3; attemptA++) {
        await roomIn();
        const zA = await waitNaturalZombie();
        const deathA = await attackUntilDead(bot1, zA, 60_000);
        killedA++;
        await rcon(`tp ${BOT1} ${deathA.x.toFixed(2)} ${deathA.y.toFixed(2)} ${deathA.z.toFixed(2)}`);
        await ctx.sleep(2_500);
        xpAfterA = await xpTotal(BOT1);
        fleshA = countItem(bot1, "rotten_flesh");
        ctx.note(
          `looting positive attempt ${killedA}: xp ${xpBeforeA}->${xpAfterA} flesh=${fleshA} killed=${killedA}`
        );
        if (fleshA >= 1 && xpAfterA > xpBeforeA) break;
      }
      ctx.note(`looting positive: xp ${xpBeforeA}->${xpAfterA} flesh=${fleshA} killed=${killedA}`);
      if (fleshA < 1) throw new Error(`natural adult zombie dropped no rotten flesh (flesh=${fleshA})`);
      if (xpAfterA <= xpBeforeA) throw new Error(`natural adult zombie gave no XP (${xpBeforeA}->${xpAfterA})`);

      // (b) 拾得非複製対照：CanPickUpLoot:1b の自然個体に拾得させ、拾得品は増えず固有素材/XPは独立発生する
      // 召喚・拾得確認中は bot1 を屋根真上（DARK_ROOM_WAIT・暗室床から 32 ブロック）へ退避させ、bot1 自身が拾う誤認を防ぐ。
      async function retreatBot1ToWaitPoint() {
        await ensureAlive(bot1, "B248-9 (b) 拾得前退避", true);
        await safeTp(
          bot1,
          DARK_ROOM_WAIT.x + 0.5,
          DARK_ROOM_WAIT.y,
          DARK_ROOM_WAIT.z + 0.5,
          "B248-9 (b) pickup wait"
        );
        await ctx.sleep(300);
      }
      let pickupConfirmed = false;
      let zB = null;
      let deathB = null;
      let xpBeforeB = 0;
      for (let attempt = 0; attempt < 10 && !pickupConfirmed; attempt++) {
        await waitNaturalZombie(90_000);
        await retreatBot1ToWaitPoint();
        await rcon("tag @e[tag=b248_pickup_z] remove b248_pickup_z");
        await rcon("tag @e[tag=b248_adult_cand] remove b248_adult_cand");
        await rcon(`execute as @e[type=minecraft:zombie,x=${DARK_ROOM.x0},y=${DARK_ROOM.floorY},z=${DARK_ROOM.z0},dx=${DARK_ROOM.x1 - DARK_ROOM.x0},dy=${DARK_ROOM.topY - DARK_ROOM.floorY},dz=${DARK_ROOM.z1 - DARK_ROOM.z0}] unless entity @s[nbt={IsBaby:1b}] run tag @s add b248_adult_cand`);
        await rcon("tag @e[tag=b248_adult_cand,limit=1] add b248_pickup_z");
        await rcon("tag @e[tag=b248_adult_cand] remove b248_adult_cand");
        const taggedOut = await rcon(`execute if entity @e[tag=b248_pickup_z]`);
        const tagged = /Test passed/.test(taggedOut) || parseCount(taggedOut) > 0;
        ctx.note(`pickup attempt ${attempt}: natural adult zombie tagged=${tagged} (${taggedOut.slice(0, 120)})`);
        if (!tagged) {
          // 拾える個体が居ない場合は既存ゾンビを遠方退避し、次サイクルの自然スポーンを待つ
          await rcon(
            `tp @e[type=minecraft:zombie,x=${DARK_ROOM.x0},y=${DARK_ROOM.floorY},z=${DARK_ROOM.z0},dx=${DARK_ROOM.x1 - DARK_ROOM.x0},dy=${DARK_ROOM.topY - DARK_ROOM.floorY},dz=${DARK_ROOM.z1 - DARK_ROOM.z0}] 0 -200 0`
          );
          continue;
        }
        const preEquip = await rcon(`data get entity @e[tag=b248_pickup_z,limit=1] equipment.mainhand`);
        if (preEquip.includes("has the following entity data")) {
          ctx.note(`pickup attempt ${attempt}: skip armed zombie (${preEquip.slice(0, 120)})`);
          await rcon("tp @e[tag=b248_pickup_z] 0 -200 0");
          await rcon("tag @e[tag=b248_pickup_z] remove b248_pickup_z");
          continue;
        }
        // 暗室内に拾得対象だけを残し、別個体による横取り・誤討伐を防ぐ（非殺傷で遠方へ退避）
        await rcon(
          `tp @e[type=minecraft:zombie,tag=!b248_pickup_z,x=${DARK_ROOM.x0},y=${DARK_ROOM.floorY},z=${DARK_ROOM.z0},dx=${DARK_ROOM.x1 - DARK_ROOM.x0},dy=${DARK_ROOM.topY - DARK_ROOM.floorY},dz=${DARK_ROOM.z1 - DARK_ROOM.z0}] 0 -200 0`
        );
        // EntitySpawnReason=NATURAL は維持し、装備 NBT は一切改変せず、拾得能力（CanPickUpLoot）のみ有効化して実拾得させる
        await rcon("data merge entity @e[tag=b248_pickup_z,limit=1] {CanPickUpLoot:1b}");
        // bot1 は DARK_ROOM_WAIT に居るためダイヤを拾えない
        await rcon(
          `execute at @e[tag=b248_pickup_z,limit=1] run summon minecraft:item ~ ~0.2 ~ {PickupDelay:0s,Item:{id:"minecraft:diamond",count:1}}`
        );
        await ctx.sleep(4_000);
        const taggedOut2 = await rcon(`execute if entity @e[tag=b248_pickup_z]`);
        const taggedStillThere = /Test passed/.test(taggedOut2) || parseCount(taggedOut2) > 0;
        const itemOut = await rcon(
          `execute at @e[tag=b248_pickup_z,limit=1] if entity @e[type=minecraft:item,distance=..3]`
        );
        const itemStillThere = /Test passed/.test(itemOut) || parseCount(itemOut) > 0;
        // サーバー権威の装備データで拾得確認する（距離3mのアイテム不在だけではゾンビ移動で偽陽性になるため確定条件にしない）
        let equipOut = "";
        let handOut = "";
        let diamondInEquipment = false;
        if (taggedStillThere) {
          equipOut = await rcon(`data get entity @e[tag=b248_pickup_z,limit=1] equipment`);
          diamondInEquipment = String(equipOut).includes("minecraft:diamond");
          if (!diamondInEquipment) {
            // equipment が空/非対応の場合に備え、HandItems もフォールバック確認する
            handOut = await rcon(`data get entity @e[tag=b248_pickup_z,limit=1] HandItems`);
            diamondInEquipment = String(handOut).includes("minecraft:diamond");
          }
        }
        const pickupDiamondConfirmed = taggedStillThere && diamondInEquipment;
        ctx.note(
          `pickup attempt ${attempt}: taggedStillThere=${taggedStillThere} groundItemStillThere=${itemStillThere} diamondInEquipment=${diamondInEquipment} equipment=(${String(equipOut).slice(0, 200)}) handItems=(${String(handOut).slice(0, 200)}) itemOut=(${itemOut.slice(0, 120)})`
        );
        // 装備データでダイヤが確認できた場合のみ拾得確定
        if (pickupDiamondConfirmed) {
          pickupConfirmed = true;
          const dcOut = await rcon("data get entity @e[tag=b248_pickup_z,limit=1] drop_chances");
          const persistOut = await rcon("data get entity @e[tag=b248_pickup_z,limit=1] PersistenceRequired");
          ctx.note(`pickup confirmed nbt: drop_chances=(${String(dcOut).slice(0, 160)}) persist=(${String(persistOut).slice(0, 80)})`);
        } else {
          await rcon(
            `kill @e[type=minecraft:item,x=${DARK_ROOM.x0},y=${DARK_ROOM.floorY},z=${DARK_ROOM.z0},dx=${DARK_ROOM.x1 - DARK_ROOM.x0},dy=${DARK_ROOM.topY - DARK_ROOM.floorY},dz=${DARK_ROOM.z1 - DARK_ROOM.z0}]`
          );
          await rcon("tp @e[tag=b248_pickup_z] 0 -200 0");
          await rcon(`tag @e[tag=b248_pickup_z] remove b248_pickup_z`);
        }
      }
      if (!pickupConfirmed) throw new Error("CanPickUpLoot natural zombie pickup not confirmed after 10 attempts");
      // 拾得確定〜kill完了までの環境干渉防止: doMobSpawning を止め、対象周辺の敵対モブを非殺傷退避する。
      // 前回実行では暗室付近の Creeper/Witch の爆発連鎖でドロップしたダイヤが消失したフレークがあった。
      function parsePos(raw) {
        const match = String(raw).match(/\[([^\]]+)\]/);
        if (!match) return null;
        const nums = match[1].match(/-?\d+(?:\.\d+)?/g);
        if (!nums || nums.length < 3) return null;
        return { x: Number(nums[0]), y: Number(nums[1]), z: Number(nums[2]) };
      }
      async function evacuateHostilesAroundPickup() {
        for (const type of [
          "zombie",
          "creeper",
          "skeleton",
          "spider",
          "cave_spider",
          "witch",
          "enderman",
          "drowned",
          "slime",
          "husk",
          "stray",
          "phantom",
          "zombie_villager",
        ]) {
          await rcon(
            `execute at @e[tag=b248_pickup_z,limit=1] run tp @e[type=minecraft:${type},tag=!b248_pickup_z,distance=..32] 0 -200 0`
          );
        }
      }
      let prevDoMobSpawning = null;
      let fleshB = 0;
      try {
      const grOut = await rcon("gamerule doMobSpawning");
      if (/false/i.test(grOut)) {
        prevDoMobSpawning = "false";
      } else if (/true/i.test(grOut)) {
        prevDoMobSpawning = "true";
      } else {
        ctx.note(`WARNING doMobSpawning current value unparseable, left unchanged: ${String(grOut).slice(0, 160)}`);
      }
      if (prevDoMobSpawning && prevDoMobSpawning !== "false") {
        await rcon("gamerule doMobSpawning false");
      }
      // 屋根上のまま装備を整え、XP基準を記録してから対象の隣へ降ろす
      await rcon(`clear ${BOT1}`);
      await rcon(`give ${BOT1} minecraft:diamond_sword 1`);
      await ctx.sleep(300);
      await equipNamed(bot1, "diamond_sword", "hand");
      await rcon(`enchant ${BOT1} minecraft:looting 3`);
      xpBeforeB = await xpTotal(BOT1);
      // 4秒待機中に新規スポーンした別ゾンビを除外するため、対象以外をもう一度退避する（非殺傷）
      await rcon(
        `tp @e[type=minecraft:zombie,tag=!b248_pickup_z,x=${DARK_ROOM.x0},y=${DARK_ROOM.floorY},z=${DARK_ROOM.z0},dx=${DARK_ROOM.x1 - DARK_ROOM.x0},dy=${DARK_ROOM.topY - DARK_ROOM.floorY},dz=${DARK_ROOM.z1 - DARK_ROOM.z0}] 0 -200 0`
      );
      // 対象周辺の他敵対モブ（Creeper/Witch 等）が kill 時に干渉・爆発連鎖しないよう非殺傷で遠方へ退避し、
      // クライアント側の旧エンティティ残骸を排除するため bot1 の tp 前に 700ms 待つ（doMobSpawning は false 済み）
      await evacuateHostilesAroundPickup();
      await ctx.sleep(700);
      await rcon(`execute at @e[tag=b248_pickup_z,limit=1] run tp ${BOT1} ~1.5 ~ ~`);
      await ctx.sleep(500);
      // Kill 対象が確実に b248_pickup_z であるようサーバー側座標を取得し、最も近い個体を選ぶ（fail-closed）
      const pickupPosOut = await rcon(`data get entity @e[tag=b248_pickup_z,limit=1] Pos`);
      const pickupSrvPos = parsePos(pickupPosOut);
      if (!pickupSrvPos) {
        throw new Error(`pickup zombie server Pos parse failed: ${String(pickupPosOut).slice(0, 200)}`);
      }
      const nearbyZombies = findEntities(bot1, "zombie", 8);
      let bestZB = null;
      let bestDist = Infinity;
      for (const z of nearbyZombies) {
        const dx = z.position.x - pickupSrvPos.x;
        const dy = z.position.y - pickupSrvPos.y;
        const dz = z.position.z - pickupSrvPos.z;
        const d = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (d < bestDist) {
          bestDist = d;
          bestZB = z;
        }
      }
      if (!bestZB || bestDist > 2.0) {
        throw new Error(
          `pickup zombie not found near server Pos ${pickupSrvPos.x.toFixed(2)},${pickupSrvPos.y.toFixed(2)},${pickupSrvPos.z.toFixed(2)} (candidates=${nearbyZombies.length} bestDist=${bestDist.toFixed(2)})`
        );
      }
      zB = bestZB;
      ctx.note(
        `pickup zombie target: id=${zB.id} height=${zB.height} pos=${zB.position.x.toFixed(1)},${zB.position.y.toFixed(1)},${zB.position.z.toFixed(1)} srvPos=${pickupSrvPos.x.toFixed(2)},${pickupSrvPos.y.toFixed(2)},${pickupSrvPos.z.toFixed(2)} dist=${bestDist.toFixed(2)}`
      );
      const preKillEquip = await rcon("data get entity @e[tag=b248_pickup_z,limit=1] equipment");
      const preKillDc = await rcon("data get entity @e[tag=b248_pickup_z,limit=1] drop_chances");
      ctx.note(`pickup pre-kill: equip=(${String(preKillEquip).slice(0, 160)}) drop_chances=(${String(preKillDc).slice(0, 160)})`);
      deathB = await attackUntilDead(bot1, zB, 60_000);
      await rcon(`tp ${BOT1} ${deathB.x.toFixed(2)} ${deathB.y.toFixed(2)} ${deathB.z.toFixed(2)}`);
      await ctx.sleep(800);
      // ノックバック＋死亡時ドロップ飛散で拾得半径外に残った実ドロップを bot1 足元へ寄せて回収する（ドロップ個数は変えない）
      await rcon(`execute at ${BOT1} run tp @e[type=minecraft:item,distance=..8] ${BOT1}`);
      await ctx.sleep(2_000);
      const diamonds = countItem(bot1, "diamond");
      fleshB = countItem(bot1, "rotten_flesh");
      const xpAfterB = await xpTotal(BOT1);
      const targetAliveOut = await rcon(`execute if entity @e[tag=b248_pickup_z]`);
      const targetAlive = /Test passed/.test(targetAliveOut) || parseCount(targetAliveOut) > 0;
      ctx.note(
        `pickup kill: confirmed=${pickupConfirmed} targetAlive=${targetAlive} diamonds=${diamonds} flesh=${fleshB} xp ${xpBeforeB}->${xpAfterB}`
      );
      if (diamonds !== 1) {
        const darkRoomResidualItems = await entityCountAt(
          `@e[type=minecraft:item,x=${DARK_ROOM.x0},y=${DARK_ROOM.floorY},z=${DARK_ROOM.z0},dx=${DARK_ROOM.x1 - DARK_ROOM.x0},dy=${DARK_ROOM.topY - DARK_ROOM.floorY},dz=${DARK_ROOM.z1 - DARK_ROOM.z0}]`
        );
        const srvInv = await rcon(`data get entity ${BOT1} Inventory`);
        const nearItems = await rcon(`execute at ${BOT1} run data get entity @e[type=minecraft:item,distance=..32,limit=1] Item`);
        ctx.note(`pickup fail diag: srvInv=(${String(srvInv).slice(0, 260)}) nearItem=(${String(nearItems).slice(0, 160)})`);
        throw new Error(
          `picked-up diamond duplicated/lost: inventory diamonds=${diamonds} (expected exactly 1) darkRoomResidualItems=${darkRoomResidualItems} targetAlive=${targetAlive} srvInv=${String(srvInv).slice(0, 120)}`
        );
      }
      // Looting 3 でも腐肉 0 個は約 8.3% 起き得るため、腐肉・XP 両方の不発のみ失敗とする
      if (fleshB < 1 && xpAfterB <= xpBeforeB)
        throw new Error(`native flesh/XP did not occur independently on pickup-zombie kill (flesh=${fleshB} xp ${xpBeforeB}->${xpAfterB})`);
      } finally {
        if (prevDoMobSpawning) {
          try {
            await rcon(`gamerule doMobSpawning ${prevDoMobSpawning}`);
            ctx.note(`restored gamerule doMobSpawning=${prevDoMobSpawning} after pickup kill`);
          } catch (err) {
            ctx.note(
              `WARNING failed to restore doMobSpawning=${prevDoMobSpawning}: ${String(err && err.message ? err.message : err).slice(0, 160)}`
            );
          }
        }
      }

      // (c) 年齢分岐独立負対照：繁殖で生まれた幼体牛は追加アイテム/XP 0（バニラ幼体は無ドロップ）
      // Mineflayer は幼体でも height=1.4 を返すため、親タグ除外＋子タグ＋Age<0 で純粋な BREEDING 幼体を特定する
      await rcon(`clear ${BOT1}`);
      await rcon(`tp ${BOT1} ${AX - 5.5} ${AY + 1} ${AZ - 5.5}`);
      await ctx.sleep(400);
      await rcon(`execute at ${BOT1} run tp @e[type=minecraft:cow,distance=..16] 0 -200 0`);
      await rcon(`tag @e[tag=b248_parent_cow] remove b248_parent_cow`);
      await rcon(`tag @e[tag=b248_baby_cow] remove b248_baby_cow`);
      await rcon(`summon minecraft:cow ${AX - 5.2} ${AY + 1} ${AZ - 4.8} {Tags:["b248_parent_cow"]}`);
      await rcon(`summon minecraft:cow ${AX - 4.8} ${AY + 1} ${AZ - 5.2} {Tags:["b248_parent_cow"]}`);
      await ctx.sleep(1_200);
      await rcon(`give ${BOT1} minecraft:wheat 8`);
      await ctx.sleep(300);
      await equipNamed(bot1, "wheat", "hand");
      await rcon(`tp ${BOT1} ${AX - 5} ${AY + 1} ${AZ - 5}`);
      await ctx.sleep(500);
      const cows = findEntities(bot1, "cow", 10);
      if (cows.length < 2) throw new Error(`breeding cows not visible: ${cows.length}`);
      const feedCow = async (cow) => {
        try {
          await bot1.lookAt(cow.position.offset(0, 0.8, 0), true);
          bot1.activateEntity(cow);
        } catch {
          // 次の個体で再試行
        }
        await ctx.sleep(400);
      };
      for (const cow of cows.slice(0, 2)) await feedCow(cow);
      let babySpawned = false;
      let refeedDone = false;
      for (let poll = 0; poll < 15; poll++) {
        await ctx.sleep(1_000);
        const spawnOut = await rcon(
          `execute at ${BOT1} if entity @e[type=minecraft:cow,tag=!b248_parent_cow,distance=..12]`
        );
        if (/Test passed/.test(spawnOut) || parseCount(spawnOut) > 0) {
          babySpawned = true;
          break;
        }
        if (poll === 4 && !refeedDone) {
          refeedDone = true;
          ctx.note(`baby cow not spawned after 5s; retry feeding once (${spawnOut.slice(0, 120)})`);
          for (const cow of cows.slice(0, 2)) await feedCow(cow);
        }
      }
      if (!babySpawned) throw new Error("baby cow (BREEDING) not spawned within 15s after feeding");
      await rcon(
        `execute at ${BOT1} run tag @e[type=minecraft:cow,tag=!b248_parent_cow,distance=..12,limit=1] add b248_baby_cow`
      );
      const ageOut = await rcon(`data get entity @e[tag=b248_baby_cow,limit=1] Age`);
      const ageMatch =
        ageOut.match(/Age"?\s*:\s*(-?\d+)/) ||
        ageOut.match(/entity data:\s*(-?\d+)/) ||
        ageOut.match(/:\s*(-?\d+)\s*$/);
      if (!ageMatch) throw new Error(`baby cow Age could not be parsed: ${ageOut.slice(0, 200)}`);
      const babyAge = Number(ageMatch[1]);
      ctx.note(`baby cow (BREEDING) tagged: Age=${babyAge} (${ageOut.slice(0, 160)})`);
      if (!(babyAge < 0))
        throw new Error(`tagged baby cow is not a juvenile (Age=${babyAge}): ${ageOut.slice(0, 200)}`);
      await rcon(`tp @e[tag=b248_parent_cow] 0 -200 0`);
      await rcon(`clear ${BOT1}`);
      await rcon(`give ${BOT1} minecraft:diamond_sword 1`);
      await ctx.sleep(300);
      await equipNamed(bot1, "diamond_sword", "hand");
      await rcon(`enchant ${BOT1} minecraft:looting 3`);
      const xpBeforeC = await xpTotal(BOT1);
      await rcon(`execute at @e[tag=b248_baby_cow,limit=1] run tp ${BOT1} ~1.2 ~ ~`);
      await ctx.sleep(400);
      const baby = findEntities(bot1, "cow", 8)[0] || null;
      if (!baby) throw new Error("baby cow (BREEDING, tagged) not visible after tp beside it");
      const deathC = await attackUntilDead(bot1, baby, 45_000);
      await rcon(`tp ${BOT1} ${deathC.x.toFixed(2)} ${deathC.y.toFixed(2)} ${deathC.z.toFixed(2)}`);
      await ctx.sleep(2_500);
      const xpAfterC = await xpTotal(BOT1);
      const beef = countItem(bot1, "beef") + countItem(bot1, "cooked_beef");
      const leather = countItem(bot1, "leather");
      ctx.note(`baby cow negative: xp ${xpBeforeC}->${xpAfterC} beef=${beef} leather=${leather}`);
      if (xpAfterC !== xpBeforeC) throw new Error(`baby cow granted XP bonus (age gate leak): ${xpBeforeC}->${xpAfterC}`);
      if (beef !== 0 || leather !== 0) throw new Error(`baby cow granted native bonus drops: beef=${beef} leather=${leather}`);
      return `adult positive ok (flesh=${fleshA}); pickup non-dup ok (diamonds=1, flesh=${fleshB}, confirmed=${pickupConfirmed}); baby-age negative ok (xpDelta=0)`;
    }, 600_000);

    await ctx.step("B248-10 券保護: 確定消費入口で正規券を拒否し普通紙を正常受理する", async () => {
      await rcon(`clear ${BOT1}`);
      await rcon(`execute positioned ${AX + 2} ${AY} ${AZ + 11} run kill @e[type=!minecraft:player,distance=..24]`);
      await ctx.sleep(200);
      await rcon(`fill ${AX + 1} ${AY - 1} ${AZ + 8} ${AX + 3} ${AY - 1} ${AZ + 13} minecraft:stone`);
      await rcon(`setblock ${AX + 2} ${AY} ${AZ + 10} minecraft:crafting_table`);
      await rcon(`fill ${AX + 1} ${AY - 1} ${AZ + 8} ${AX + 3} ${AY - 1} ${AZ + 13} minecraft:stone`);
      await rcon(`tp ${BOT1} ${AX + 2.5} ${AY + 1} ${AZ + 9.5}`);
      await ctx.sleep(400);
      // tp後に床が抜けて落下していないか確認し、低ければ床再設置＋tpを1回やり直す
      if ((bot1.entity?.position?.y ?? AY) < AY - 1.5) {
        await rcon(`fill ${AX + 1} ${AY - 1} ${AZ + 8} ${AX + 3} ${AY - 1} ${AZ + 13} minecraft:stone`);
        await rcon(`tp ${BOT1} ${AX + 2.5} ${AY + 1} ${AZ + 9.5}`);
        await ctx.sleep(400);
      }
      const tableBlock = blockAt(bot1, AX + 2, AY, AZ + 10);
      if (!tableBlock) throw new Error("crafting table missing");
      // ViaVersion 経由の bot.craft() は結果スロット取得前に無エラー終了し得るため、
      // 作業台を明示的に開き、紙1＋火薬1（不定形レシピ）を手動 clickWindow で投入する。
      async function attemptPaperGunpowderCraft(label) {
        let cWin = null;
        for (let attempt = 1; attempt <= 3 && !cWin; attempt++) {
          if (bot1.currentWindow) { bot1.closeWindow(bot1.currentWindow); await ctx.sleep(300); }
          if ((bot1.entity?.position?.y ?? AY) < AY - 1.5) {
            await rcon(`fill ${AX + 1} ${AY - 1} ${AZ + 8} ${AX + 3} ${AY - 1} ${AZ + 13} minecraft:stone`);
            await rcon(`tp ${BOT1} ${AX + 2.5} ${AY + 1} ${AZ + 9.5}`);
            await ctx.sleep(400);
          }
          bot1.setQuickBarSlot(8);
          await ctx.sleep(200);
          await bot1.lookAt(tableBlock.position.offset(0.5, 0.5, 0.5), true);
          await ctx.sleep(150);
          const openedWinP = new Promise((resolve, reject) => {
            const timer = setTimeout(() => {
              bot1.removeListener("windowOpen", onOpen);
              reject(new Error(`${label}: crafting window did not open (windowOpen timeout)`));
            }, 2_500);
            function onOpen(win) {
              clearTimeout(timer);
              bot1.removeListener("windowOpen", onOpen);
              resolve(win);
            }
            bot1.on("windowOpen", onOpen);
          });
          openedWinP.catch(() => {});
          try {
            await bot1.activateBlock(tableBlock);
            cWin = await openedWinP;
          } catch {
            cWin = null;
          }
          if (!cWin) await ctx.sleep(500);
        }
        if (!cWin) {
          throw new Error(`${label}: crafting window did not open after 3 attempts (botPos=${JSON.stringify(bot1.entity?.position)} held=${bot1.heldItem?.name || "none"} curWin=${bot1.currentWindow?.type || "none"})`);
        }
        const slotCount = cWin.slots ? cWin.slots.length : 0;
        if (slotCount !== 46 || String(cWin.type || "").includes("generic_9x3")) {
          if (bot1.currentWindow) bot1.closeWindow(bot1.currentWindow);
          throw new Error(`${label}: unexpected crafting window type=${cWin.type} slots=${slotCount}`);
        }
        const paperIdx = cWin.slots.findIndex((s, idx) => idx >= 10 && s != null && s.name === "paper");
        const gpIdx = cWin.slots.findIndex((s, idx) => idx >= 10 && s != null && s.name === "gunpowder");
        if (paperIdx < 0 || gpIdx < 0) {
          if (bot1.currentWindow) bot1.closeWindow(bot1.currentWindow);
          throw new Error(`${label}: paper/gunpowder not found in crafting window player slots (paperIdx=${paperIdx} gpIdx=${gpIdx})`);
        }
        await bot1.clickWindow(paperIdx, 0, 0); await ctx.sleep(150); await bot1.clickWindow(1, 0, 0); await ctx.sleep(200);
        await bot1.clickWindow(gpIdx, 0, 0); await ctx.sleep(150); await bot1.clickWindow(2, 0, 0); await ctx.sleep(400);
        for (let waited = 0; waited < 2000 && !cWin.slots[0]; waited += 100) await ctx.sleep(100);
        const preview = cWin.slots[0] ? cWin.slots[0].name : "empty";
        let clickErr = "";
        try { await bot1.clickWindow(0, 0, 1); } catch (e) { clickErr = String(e.message || e).slice(0, 120); }
        await ctx.sleep(500);
        if (bot1.currentWindow) bot1.closeWindow(bot1.currentWindow);
        await ctx.sleep(600);
        return {
          winType: cWin.type,
          preview,
          clickErr,
          rockets: countItem(bot1, "firework_rocket"),
          papers: countItem(bot1, "paper"),
          gunpowder: countItem(bot1, "gunpowder"),
        };
      }

      // 正規券1枚＋火薬1でのみクラフトを試みる → 拒否され枚数不変
      await rcon(`clear ${BOT1}`);
      await rcon(`gacha ticket give common 1 ${BOT1}`);
      await rcon(`give ${BOT1} minecraft:gunpowder 1`);
      await ctx.sleep(600);
      if (countItem(bot1, "paper") !== 1) throw new Error(`expected 1 ticket paper, got ${countItem(bot1, "paper")}`);
      const ticketRes = await attemptPaperGunpowderCraft("ticket-craft");
      ctx.note(`ticket craft: preview=${ticketRes.preview} rockets=${ticketRes.rockets} papers=${ticketRes.papers} gp=${ticketRes.gunpowder} err=${ticketRes.clickErr || "none"}`);
      if (ticketRes.rockets !== 0) throw new Error(`gacha ticket was consumed by crafting (rockets=${ticketRes.rockets})`);
      if (ticketRes.papers !== 1) throw new Error(`ticket count changed during rejected craft: ${ticketRes.papers} (expected 1)`);

      // 普通紙での正対照：同じ投入で firework_rocket が成立すること
      await rcon(`clear ${BOT1}`);
      await rcon(`give ${BOT1} minecraft:paper 1`);
      await rcon(`give ${BOT1} minecraft:gunpowder 1`);
      await ctx.sleep(600);
      const plainRes = await attemptPaperGunpowderCraft("plain-craft");
      ctx.note(`plain craft: preview=${plainRes.preview} rockets=${plainRes.rockets} papers=${plainRes.papers} gp=${plainRes.gunpowder} err=${plainRes.clickErr || "none"}`);
      if (plainRes.rockets < 1) throw new Error(`plain paper craft did not produce firework_rocket (positive control failed: preview=${plainRes.preview} papers=${plainRes.papers} gp=${plainRes.gunpowder})`);

      // かまど燃料スロットへ正規券を入れようとしても枚数が変わらないこと
      await rcon(`clear ${BOT1}`);
      await rcon(`execute positioned ${AX + 2} ${AY} ${AZ + 11} run kill @e[type=!minecraft:player,distance=..24]`);
      await ctx.sleep(200);
      await rcon(`setblock ${AX + 2} ${AY} ${AZ + 12} minecraft:furnace`);
      await rcon(`setblock ${AX + 2} ${AY} ${AZ + 11} minecraft:air`);
      await rcon(`fill ${AX + 1} ${AY - 1} ${AZ + 8} ${AX + 3} ${AY - 1} ${AZ + 13} minecraft:stone`);
      await rcon(`gacha ticket give common 3 ${BOT1}`);
      await ctx.sleep(500);
      await rcon(`tp ${BOT1} ${AX + 2.5} ${AY} ${AZ + 11.5}`);
      await ctx.sleep(200);
      await ctx.sleep(200);
      // tp後400ms時点で床が抜けて落下していないか確認し、低ければ床再設置＋tpを最大2回やり直す
      for (let tpRetry = 0; tpRetry < 2; tpRetry++) {
        const botY = bot1.entity?.position?.y;
        if (botY == null || botY >= AY - 0.5) break;
        await rcon(`fill ${AX + 1} ${AY - 1} ${AZ + 8} ${AX + 3} ${AY - 1} ${AZ + 13} minecraft:stone`);
        await rcon(`tp ${BOT1} ${AX + 2.5} ${AY} ${AZ + 11.5}`);
        await ctx.sleep(400);
      }
      const botYAfterTp = bot1.entity?.position?.y;
      if (botYAfterTp != null && botYAfterTp < AY - 0.5) {
        throw new Error(
          `bot still below furnace floor after tp retries (botPos=${bot1.entity?.position} y=${botYAfterTp} expectedY>=${AY - 0.5})`
        );
      }
      await ctx.sleep(200);
      let furnaceBlock = blockAt(bot1, AX + 2, AY, AZ + 12);
      for (let furnaceRetry = 0; furnaceRetry < 3 && (!furnaceBlock || furnaceBlock.name !== "furnace"); furnaceRetry++) {
        await rcon(`setblock ${AX + 2} ${AY} ${AZ + 12} minecraft:furnace`);
        await ctx.sleep(300);
        furnaceBlock = blockAt(bot1, AX + 2, AY, AZ + 12);
      }
      if (!furnaceBlock || furnaceBlock.name !== "furnace") {
        let serverFurnace = "unknown";
        try {
          serverFurnace = String(await rcon(`execute if block ${AX + 2} ${AY} ${AZ + 12} minecraft:furnace`)).trim().slice(0, 200);
        } catch (err) {
          serverFurnace = `error:${String(err && err.message ? err.message : err).slice(0, 200)}`;
        }
        throw new Error(
          `furnace missing or wrong block: ${furnaceBlock ? furnaceBlock.name : "none"} botPos=${bot1.entity?.position} server=${serverFurnace}`
        );
      }
      ctx.note(`furnace block: name=${furnaceBlock.name} pos=${furnaceBlock.position} botPos=${bot1.entity?.position}`);
      let fWin = null;
      for (let attempt = 1; attempt <= 3 && !fWin; attempt++) {
        if (bot1.currentWindow) { bot1.closeWindow(bot1.currentWindow); await ctx.sleep(300); }
        bot1.setQuickBarSlot(8);
        await ctx.sleep(200);
        await bot1.lookAt(furnaceBlock.position.offset(0.5, 0.5, 0.5), true);
        const openedWinP = new Promise((resolve, reject) => {
          const timer = setTimeout(() => {
            bot1.removeListener("windowOpen", onOpen);
            reject(new Error("furnace window did not open (windowOpen timeout)"));
          }, 3_500);
          function onOpen(win) {
            clearTimeout(timer);
            bot1.removeListener("windowOpen", onOpen);
            resolve(win);
          }
          bot1.on("windowOpen", onOpen);
        });
        openedWinP.catch(() => {});
        try {
          await bot1.activateBlock(furnaceBlock);
          fWin = await openedWinP;
        } catch {
          fWin = null;
        }
        if (!fWin) await ctx.sleep(300);
      }
      if (!fWin) {
        throw new Error(`timeout waiting for furnace window after 3 attempts (block=${furnaceBlock.name} pos=${bot1.entity?.position} held=${bot1.heldItem?.name || "none"} curWin=${bot1.currentWindow?.type || "none"})`);
      }
      if (!fWin || fWin.type === "minecraft:generic_9x3" || fWin.type === "generic_9x3" || fWin.slots.length !== 39) {
        if (fWin) bot1.closeWindow(fWin);
        throw new Error(`unexpected window during furnace fuel test: type=${fWin ? fWin.type : "none"} slots=${fWin ? fWin.slots.length : 0}`);
      }
      const paperSlotIdx = fWin.slots.findIndex((s, idx) => idx >= 3 && s != null && s.name === "paper");
      if (paperSlotIdx < 0) throw new Error("ticket paper not found in furnace window player slots");
      let furnaceErr = "";
      try {
        await bot1.clickWindow(paperSlotIdx, 0, 0);
        await ctx.sleep(200);
        await bot1.clickWindow(1, 0, 0);
        await ctx.sleep(400);
      } catch (err) {
        furnaceErr = String(err && err.message ? err.message : err).slice(0, 120);
      }
      if (fWin.slots[1] != null) {
        if (bot1.currentWindow) bot1.closeWindow(bot1.currentWindow);
        throw new Error(`ticket entered furnace fuel slot: ${fWin.slots[1].name}`);
      }
      if (bot1.currentWindow) bot1.closeWindow(bot1.currentWindow);
      await ctx.sleep(600);
      if (countItem(bot1, "paper") !== 3) {
        throw new Error(`ticket consumed as furnace fuel: papers=${countItem(bot1, "paper")} err=${furnaceErr}`);
      }
      ctx.note(`furnace fuel slot rejected ticket (winType=${fWin.type} slot1=${fWin.slots[1] ? fWin.slots[1].name : "empty"} err=${furnaceErr || "none"})`);
      return "craft-matrix ticket reject ok; plain-paper positive ok; furnace-fuel ticket reject ok";
    }, 300_000);

    await ctx.step("B248-11 本体天井: odds文言・決定論的天井強制（pity set）・天井リロール導線", async () => {
      const cfg = readGachaConfig();
      const thrMatch = cfg.match(/pity-threshold:\s*(\d+)/);
      const threshold = thrMatch ? Number(thrMatch[1]) : 50;
      const oddsOut = await chatCollect(bot1, "/gacha odds", 5_000);
      ctx.note(`odds: ${oddsOut.slice(0, 300)}`);
      if (!oddsOut.includes(`${threshold}回目`) || !oddsOut.includes(`連続${threshold - 1}回`)) {
        throw new Error(`odds text does not match threshold=${threshold}: ${oddsOut.slice(0, 300)}`);
      }

      // 本体天井の検証方式（決定論的3段）:
      // Step A: 通常10連開封の実測（消費10・台帳streak記録）。
      // Step B: RCON `gacha pity set` で streak を threshold-1 へセット（異常系ガード含む）。
      // Step C: ちょうど threshold 回目の1連で [天井] 強制発火と streak->0 リセットを検証する。
      // 自然上振れ待ちのループは廃止する（threshold=90・上振れ率10%では89連連続ハズレが非現実的なため）。
      function readUpsideStreak() {
        try {
          const rows = ledgerQuery(
            "SELECT * FROM gacha_upside_pity WHERE player_uuid = ? AND rarity = 'COMMON'",
            [uuid1]
          );
          if (!rows.length) return null;
          const v = rowVal(rows[0], ["streak", "miss_streak", "consecutive", "count", "pity_streak", "value"]);
          return v === undefined ? null : Number(v);
        } catch {
          return null;
        }
      }
      function readConsumedFulfilled() {
        try {
          const r = ledgerQuery(
            "SELECT COALESCE(SUM(verified_consumed),0) AS s FROM ticket_consumptions WHERE player_uuid = ? AND state = 'FULFILLED'",
            [uuid1]
          );
          return Number(r[0].s);
        } catch {
          return null;
        }
      }
      // Step A（通常10連開封の実測）:
      const consumedStart = readConsumedFulfilled();
      ctx.note(`upside threshold=${threshold} consumedStart=${consumedStart}`);
      await rcon(`clear ${BOT1}`);
      await rcon(`fugujobs grant ${BOT1} 20000`);
      await rcon(`gacha ticket give common 10 ${BOT1}`);
      await ctx.sleep(300);
      await pause(bot1);
      const summaryP = ctx.bots.waitMessage(
        bot1,
        (l) => {
          const s = strip(l);
          return s.includes("まとめ開封") && s.includes("×10連");
        },
        30_000
      );
      bot1.chat("/gacha open10 common");
      const summaryLine = strip(await summaryP).slice(0, 160);
      await ctx.sleep(900);
      const consumedAfter10 = readConsumedFulfilled();
      if (consumedStart === null || consumedAfter10 === null || consumedAfter10 - consumedStart !== 10) {
        throw new Error(
          `verified_consumed delta=${consumedStart !== null && consumedAfter10 !== null ? consumedAfter10 - consumedStart : null} expected 10 (summary=${summaryLine})`
        );
      }
      const streakAfter10 = readUpsideStreak();
      ctx.note(`step A open10 verified: consumedDelta=10 streakAfter10=${streakAfter10} summary=${summaryLine.slice(0, 80)}`);
      if (streakAfter10 === null) {
        throw new Error("upside streak not recorded in ledger after open10 (readUpsideStreak() === null)");
      }

      // Step B（RCON `gacha pity set` による threshold-1 セット＆異常系ガード確認）:
      await rconErr(`gacha pity set ${uuid1} common -1`, /^ERR NEGATIVE_COUNT\b/, "pity set negative count");
      await rconErr(`gacha pity set ${uuid1} gokujo 1`, /^ERR INVALID_SOURCE\b/, "pity set invalid source");
      await rconErr(`gacha pity set b248nosuchplayer999 common 1`, /^ERR UNKNOWN_PLAYER\b/, "pity set unknown player");
      await rconOk(
        `gacha pity set ${uuid1} common ${threshold - 1}`,
        new RegExp(`^OK pity-set ${uuid1} COMMON=${threshold - 1}/${threshold}\\b`),
        "pity set threshold-1"
      );
      const streakAfterSet = readUpsideStreak();
      if (streakAfterSet !== threshold - 1) {
        throw new Error(`pity set did not persist streak=${threshold - 1}: readUpsideStreak()=${streakAfterSet}`);
      }
      ctx.note(`step B pity set verified: streak=${streakAfterSet} threshold=${threshold}`);

      // Step C（ちょうど threshold 回目の1連で [天井] 強制発火＆streak -> 0 リセット検証）:
      const consumedBeforeForced = readConsumedFulfilled();
      const seenMessages = [];
      const msgMark = seenMessages.length;
      const onMsgCollect = (m) => seenMessages.push(strip(m));
      bot1.on("messagestr", onMsgCollect);
      let forcedSummaryLine = "";
      try {
        await rcon(`clear ${BOT1}`);
        await rcon(`fugujobs grant ${BOT1} 20000`);
        await rcon(`gacha ticket give common 1 ${BOT1}`);
        await ctx.sleep(300);
        await pause(bot1);
        const forcedP = ctx.bots.waitMessage(
          bot1,
          (l) => {
            const s = strip(l);
            return s.includes("✦ ガチャ") || (s.includes("まとめ開封") && s.includes("×1連"));
          },
          30_000
        );
        bot1.chat("/gacha open10 common");
        forcedSummaryLine = strip(await forcedP).slice(0, 160);
        await ctx.sleep(900);
      } finally {
        bot1.removeListener("messagestr", onMsgCollect);
      }
      const forcedChunk = seenMessages.slice(msgMark).join("\n");
      const sawFreeSpin = forcedChunk.includes("無料スピン") || forcedSummaryLine.includes("無料スピン");
      if (!forcedChunk.includes("[天井]")) {
        throw new Error(`forced pull at streak=${threshold - 1} did not produce [天井] outcome (summary=${forcedSummaryLine})`);
      }
      const streakAfterForced = readUpsideStreak();
      if (!sawFreeSpin) {
        if (streakAfterForced !== 0) {
          throw new Error(`pity did not reset streak to 0: readUpsideStreak()=${streakAfterForced} freeSpin=${sawFreeSpin}`);
        }
      } else if (streakAfterForced !== 0 && streakAfterForced !== 1) {
        // 天井で 0 リセット後に無料スピン1回分（非上振れで streak=1）だけ許容する。
        throw new Error(`pity did not reset streak to 0 (free spin allows +1): readUpsideStreak()=${streakAfterForced} freeSpin=${sawFreeSpin}`);
      }
      const consumedAfterForced = readConsumedFulfilled();
      if (
        consumedBeforeForced === null ||
        consumedAfterForced === null ||
        consumedAfterForced - consumedBeforeForced !== 1
      ) {
        throw new Error(
          `verified_consumed delta=${consumedBeforeForced !== null && consumedAfterForced !== null ? consumedAfterForced - consumedBeforeForced : null} expected 1 for forced pull`
        );
      }
      ctx.note(`pity forced verified (deterministic): threshold=${threshold} streak ${threshold - 1}->${streakAfterForced} freeSpin=${sawFreeSpin} consumedDelta=10+1`);

      // 天井リロール導線（B-292）: /gacha pull で CLASSIC セッションを開き、チェストGUIなしで
      // 結果チャット＋クリックボタン（[ 受け取る ] / [ 再抽選 ]）→ /gacha reroll メニュー →
      // /gacha reroll full（FULL 課金・再抽選でセッション版が進むこと）を検証する。
      await rcon(`fugujobs grant ${BOT1} 20000`);
      await rcon(`clear ${BOT1}`);
      await ctx.sleep(300);
      // B-292: /gacha pull はチェストウィンドウを開かず、結果＋ボタン行をチャットで出す。残高は 20000 grant 済み。FULL リロール COMMON 費用は 7000 coin なので足りる想定。
      // 送信前にメッセージ収集と結果待ち、windowOpen 監視を開始する（開いたら閉じて明示エラー）。
      const pullSeen = [];
      const onPullMsg = (m) => pullSeen.push(strip(m));
      let openedWindow = null;
      const onPullWindow = (win) => {
        openedWindow = win;
        try {
          bot1.closeWindow(win);
        } catch {
          // close 失敗時も openedWindow 記録で後段の明示エラー判定に使う
        }
      };
      bot1.on("messagestr", onPullMsg);
      bot1.on("windowOpen", onPullWindow);
      let pullResultLine = "";
      try {
        await pause(bot1);
        const pullResultP = ctx.bots.waitMessage(
          bot1,
          (l) => {
            const s = strip(l);
            return s.includes("受け取る") && (s.includes("再選") || s.includes("再抽選"));
          },
          20_000
        );
        bot1.chat("/gacha pull");
        pullResultLine = strip(await pullResultP).slice(0, 300);
      } catch (err) {
        if (openedWindow) {
          throw new Error(
            `chest window opened after /gacha pull (B-292 forbids chest GUI). recent=${pullSeen.slice(-8).join(" | ").slice(0, 800)}`
          );
        }
        throw new Error(
          `gacha pull result+button line (受け取る/再選) not received within timeout: ${String(err && err.message ? err.message : err).slice(0, 300)} recent=${pullSeen.slice(-8).join(" | ").slice(0, 800)}`
        );
      } finally {
        bot1.removeListener("messagestr", onPullMsg);
        bot1.removeListener("windowOpen", onPullWindow);
      }
      if (openedWindow) {
        if (bot1.currentWindow) bot1.closeWindow(bot1.currentWindow);
        throw new Error(
          `chest window opened after /gacha pull (B-292 forbids chest GUI). recent=${pullSeen.slice(-8).join(" | ").slice(0, 800)}`
        );
      }
      if (bot1.currentWindow != null) {
        const openedWin = bot1.currentWindow;
        bot1.closeWindow(openedWin);
        throw new Error(
          `chest window opened after /gacha pull (B-292 forbids chest GUI; currentWindow != null). recent=${pullSeen.slice(-8).join(" | ").slice(0, 800)}`
        );
      }
      ctx.note(`gacha pull result button line: ${pullResultLine}`);
      let versionBefore = null;
      let versionQueryError = null;
      let sessionRows0 = false;
      try {
        const r = ledgerQuery("SELECT player_uuid, session_id, version, reroll_used, revealed, origin FROM gacha_sessions WHERE player_uuid = ? ORDER BY rowid DESC LIMIT 1", [uuid1]);
        if (r.length) versionBefore = rowVal(r[0], ["version", "session_version"]) ?? null;
        else sessionRows0 = true;
      } catch (err) {
        versionBefore = null;
        versionQueryError = String(err && err.message ? err.message : err).slice(0, 300);
      }
      // 再抽選メニュー: /gacha reroll を送り、「全部」と「やめる」を含むメニューメッセージを最大5秒待つ。
      const rerollMenuSeen = [];
      const onRerollMenuMsg = (m) => rerollMenuSeen.push(strip(m));
      bot1.on("messagestr", onRerollMenuMsg);
      let rerollMenuLine = "";
      try {
        await pause(bot1);
        const rerollMenuP = ctx.bots.waitMessage(
          bot1,
          (l) => {
            const s = strip(l);
            return s.includes("全部") && s.includes("やめる");
          },
          5_000
        );
        bot1.chat("/gacha reroll");
        rerollMenuLine = strip(await rerollMenuP).slice(0, 300);
      } catch (err) {
        throw new Error(
          `reroll menu (全部/やめる) not received within timeout after /gacha reroll: ${String(err && err.message ? err.message : err).slice(0, 300)} recent=${rerollMenuSeen.slice(-8).join(" | ").slice(0, 800)}`
        );
      } finally {
        bot1.removeListener("messagestr", onRerollMenuMsg);
      }
      ctx.note(`reroll menu line: ${rerollMenuLine}`);
      // 再抽選後の結果待ちは /gacha reroll full 送信前に登録する（台帳ポーリング中に結果が届いても取りこぼさないため）。
      const rerollSeen = [];
      const onRerollMsg = (m) => rerollSeen.push(strip(m));
      bot1.on("messagestr", onRerollMsg);
      await pause(bot1);
      const rerollResultP = ctx.bots.waitMessage(
        bot1,
        (l) => {
          const s = strip(l);
          return s.includes("受け取る") && !s.includes("再選") && !s.includes("再抽選");
        },
        15_000
      );
      // 台帳ポーリング側で先に失敗した場合も未処理 rejection にしない（await 時にはそのまま throw される）。
      rerollResultP.catch(() => {});
      bot1.chat("/gacha reroll full");
      // 課金・再抽選処理完了を待つ: 最大15秒ポーリングで gacha_sessions の version 増加（または reroll_used=1）を確認
      let versionAfter = null;
      let rerollUsed = null;
      let lastPollError = null;
      let rerollDone = false;
      const rerollDoneDeadline = Date.now() + 15_000;
      while (Date.now() < rerollDoneDeadline) {
        try {
          const r = ledgerQuery("SELECT player_uuid, session_id, version, reroll_used, revealed, origin FROM gacha_sessions WHERE player_uuid = ? ORDER BY rowid DESC LIMIT 1", [uuid1]);
          if (r.length) {
            versionAfter = rowVal(r[0], ["version", "session_version"]) ?? null;
            rerollUsed = rowVal(r[0], ["reroll_used"]) ?? null;
            if (
              (versionBefore !== null && versionAfter !== null && Number(versionAfter) > Number(versionBefore)) ||
              Number(rerollUsed) === 1
            ) {
              rerollDone = true;
              break;
            }
          }
        } catch (err) {
          versionAfter = null;
          rerollUsed = null;
          lastPollError = String(err && err.message ? err.message : err).slice(0, 300);
        }
        await ctx.sleep(300);
      }
      if (!rerollDone) {
        bot1.removeListener("messagestr", onRerollMsg);
        // タイムアウト時の切り分け用に、セッション行の有無をベストエフォートで取得（失敗しても元の throw は維持）
        let sessionCountAll = null;
        let sessionCountAllError = null;
        try {
          const c = ledgerQuery("SELECT COUNT(*) AS c FROM gacha_sessions");
          sessionCountAll = c.length ? (rowVal(c[0], ["c"]) ?? null) : null;
        } catch (err) {
          sessionCountAllError = String(err && err.message ? err.message : err).slice(0, 300);
        }
        let sessionCountPlayer = null;
        let sessionCountPlayerError = null;
        try {
          const c = ledgerQuery("SELECT COUNT(*) AS c FROM gacha_sessions WHERE player_uuid = ?", [uuid1]);
          sessionCountPlayer = c.length ? (rowVal(c[0], ["c"]) ?? null) : null;
        } catch (err) {
          sessionCountPlayerError = String(err && err.message ? err.message : err).slice(0, 300);
        }
        throw new Error(
          `reroll did not advance session version within timeout (versionBefore=${versionBefore} versionAfter=${versionAfter} reroll_used=${rerollUsed} versionQueryError=${versionQueryError} lastPollError=${lastPollError} sessionRows0=${sessionRows0} sessionCountAll=${sessionCountAll} sessionCountAllError=${sessionCountAllError} sessionCountPlayer=${sessionCountPlayer} sessionCountPlayerError=${sessionCountPlayerError})`
        );
      }
      // 再抽選後の新しい結果＋ボタン行（[ 受け取る ] のみ。再抽選ボタンは再抽選後出ない）を待ち、確定前に確認する。
      // 待ち自体は /gacha reroll full 送信前に登録済みのため、台帳ポーリング中に届いた結果も保持される。
      let rerollResultLine = "";
      try {
        rerollResultLine = strip(await rerollResultP).slice(0, 300);
      } catch (err) {
        throw new Error(
          `reroll result+button line (受け取る) not received within timeout: ${String(err && err.message ? err.message : err).slice(0, 300)} recent=${rerollSeen.slice(-8).join(" | ").slice(0, 800)}`
        );
      } finally {
        bot1.removeListener("messagestr", onRerollMsg);
      }
      if (rerollResultLine.includes("再選") || rerollResultLine.includes("再抽選")) {
        throw new Error(`reroll button still present after reroll (expected 受け取る only): ${rerollResultLine}`);
      }
      ctx.note(`reroll result button line: ${rerollResultLine}`);
      await pause(bot1);
      bot1.chat("/gacha accept");
      await ctx.sleep(400);
      let sessionRowGone = false;
      const sessionGoneDeadline = Date.now() + 5_000;
      while (Date.now() < sessionGoneDeadline) {
        try {
          if (ledgerQuery("SELECT player_uuid FROM gacha_sessions WHERE player_uuid = ?", [uuid1]).length === 0) {
            sessionRowGone = true;
            break;
          }
        } catch {
          // 一時的な台帳読み取り失敗は次回ポーリングで再試行する
        }
        await ctx.sleep(300);
      }
      if (!sessionRowGone) {
        throw new Error(`reroll session row still present after finalize (uuid=${uuid1})`);
      }
      ctx.note(`reroll session version ${versionBefore} -> ${versionAfter}`);
      if (versionBefore !== null && versionAfter !== null && !(Number(versionAfter) > Number(versionBefore))) {
        throw new Error(`reroll did not advance session version (${versionBefore} -> ${versionAfter})`);
      }
      if (versionBefore === null || versionAfter === null) {
        ctx.note("session version columns unavailable; reroll command path exercised without DB version assert");
      }
      return `odds@${threshold} ok; pity forced verified (deterministic): threshold=${threshold} streak ${threshold - 1}->0 consumedDelta=10+1; reroll path ok`;
    }, 300_000);

    await ctx.step("B248-12 Core/台帳/players/data 照合（整合性・3区分不変式・保存先解決）", async () => {
      await rcon("save-all flush");
      await ctx.sleep(1_200);

      for (const [label, db] of [["ledger", ledgerDb], ["casino", casinoDb], ["core", coreDb]]) {
        if (!fs.existsSync(db)) throw new Error(`${label} DB missing: ${db}`);
        const integ = sqlJson(db, "PRAGMA integrity_check")[0];
        const v = String(rowVal(integ, ["integrity_check"]) || "").toLowerCase();
        if (v !== "ok") throw new Error(`${label} integrity_check=${JSON.stringify(integ)}`);
      }

      const violations = ledgerQuery(
        "SELECT COUNT(*) AS c FROM delivery_entitlements WHERE confirmed_delivered_qty + confirmed_undelivered_qty + unknown_qty <> expected_qty"
      )[0].c;
      if (Number(violations) !== 0) throw new Error(`delivery 3-partition invariant violations=${violations}`);
      const unknownRows = ledgerQuery(
        "SELECT COUNT(*) AS c FROM delivery_entitlements WHERE unknown_qty > 0 AND player_uuid IN (?, ?)",
        [uuid1, uuid2]
      )[0].c;
      if (Number(unknownRows) !== 0) throw new Error(`test bots have unknown_qty>0 rows: ${unknownRows}`);
      const fulfilled = ledgerQuery(
        "SELECT COUNT(*) AS c FROM ticket_consumptions WHERE player_uuid = ? AND state = 'FULFILLED'",
        [uuid1]
      )[0].c;
      if (Number(fulfilled) < 1) throw new Error("no FULFILLED ticket_consumptions for bot1");
      const danglingStats = ledgerQuery(
        "SELECT COUNT(*) AS c FROM slot_spins WHERE player_uuid = ? AND state = 'SETTLED_TICKET_EVALUATED' AND stats_recorded = 0",
        [uuid1]
      )[0].c;
      if (Number(danglingStats) !== 0) throw new Error(`settled spins with stats_recorded=0 remain: ${danglingStats}`);

      // levelRoot 解決（players/ または level.dat を持つ最寄り祖先）＋単一候補ファイル存在
      function findLevelRoot() {
        const starts = [
          path.join(serverHome, "world", "dimensions", "minecraft", "overworld"),
          path.join(serverHome, "world"),
          serverHome,
        ];
        for (const start of starts) {
          let cur = start;
          for (let depth = 0; depth < 8; depth++) {
            if (fs.existsSync(path.join(cur, "players")) || fs.existsSync(path.join(cur, "level.dat"))) return cur;
            const parent = path.dirname(cur);
            if (parent === cur) break;
            cur = parent;
          }
        }
        return null;
      }
      const levelRoot = findLevelRoot();
      if (!levelRoot) throw new Error("levelRoot not resolvable (players/ and level.dat both absent)");
      for (const uuid of [uuid1, uuid2]) {
        const modern = path.join(levelRoot, "players", "data", `${uuid}.dat`);
        const legacy = path.join(levelRoot, "playerdata", `${uuid}.dat`);
        const hasModern = fs.existsSync(modern);
        const hasLegacy = fs.existsSync(legacy);
        if (hasModern && hasLegacy) throw new Error(`contradictory dual playerdata candidates for ${uuid}`);
        if (!hasModern && !hasLegacy) throw new Error(`playerdata file missing for ${uuid} under ${levelRoot}`);
        ctx.note(`playerdata ${uuid}: ${hasModern ? modern : legacy}`);
      }

      // 台帳側の保存先記録（パス・SHA形式）が実ファイル解決と整合すること
      const pathRows = ledgerQuery(
        "SELECT playerdata_path, playerdata_sha256_after FROM ticket_consumptions WHERE player_uuid = ? AND state = 'FULFILLED' ORDER BY rowid DESC LIMIT 3",
        [uuid1]
      );
      for (const r of pathRows) {
        const p = String(rowVal(r, ["playerdata_path"]) || "");
        const sha = String(rowVal(r, ["playerdata_sha256_after"]) || "");
        if (p && !p.replaceAll("\\", "/").endsWith(`players/data/${uuid1}.dat`) && !p.replaceAll("\\", "/").endsWith(`playerdata/${uuid1}.dat`)) {
          throw new Error(`ledger playerdata_path mismatch: ${p}`);
        }
        if (sha && !/^[0-9a-f]{64}$/i.test(sha)) throw new Error(`ledger playerdata sha malformed: ${sha.slice(0, 80)}`);
      }
      ctx.note("note: .dat gzip mtime prevents external byte-for-byte SHA reproduction; path/shape/invariants asserted instead");

      const coreTables = tableNames(coreDb);
      let coreOps = null;
      if (coreTables.has("operations")) {
        coreOps = sqlJson(coreDb, "SELECT COUNT(*) AS c FROM operations")[0].c;
      }
      ctx.note(`core tables=${[...coreTables].join(",")} operations=${coreOps}`);
      return `integrity ok x3; invariants violations=0; levelRoot=${levelRoot}; fulfilled=${fulfilled}`;
    }, 240_000);

    // B-279 D1 最小追記（既存ステップ・合否は不変）: D-1 履歴記録のサーバー側証拠。
    // B248-11 Step A と同じ open10 x10 連パターンで台帳行の増加だけを見る（件数の厳密一致は
    // 無料スピン分の記録方法に依存するため delta>=1 とし、実 delta は note/return に残す）。
    await ctx.step("B279-1 履歴記録: gacha_pull_history へ抽選結果が記録される（D-1）", async () => {
      if (!tableNames(ledgerDb).has("gacha_pull_history")) {
        throw new Error("gacha_pull_history table missing (schema v2 not applied?)");
      }
      await ensureAlive(bot1, "B279-1 開始", true);
      if (bot1.currentWindow) {
        bot1.closeWindow(bot1.currentWindow);
        await ctx.sleep(300);
      }
      const historyCount = () =>
        Number(ledgerQuery("SELECT COUNT(*) AS c FROM gacha_pull_history WHERE player_uuid = ?", [uuid1])[0].c);
      await rcon(`clear ${BOT1}`);
      await rcon(`gacha ticket give common 10 ${BOT1}`);
      await ctx.sleep(600);
      const before = historyCount();
      await pause(bot1);
      const summaryP = ctx.bots.waitMessage(
        bot1,
        (line) => {
          const s = strip(line);
          return s.includes("まとめ開封") && s.includes("×10連");
        },
        30_000
      );
      bot1.chat("/gacha open10 common");
      const summaryLine = strip(await summaryP).slice(0, 160);
      await ctx.sleep(900);
      await waitUntil("gacha_pull_history row recorded", () => historyCount() > before, 30_000);
      const after = historyCount();
      const latest = ledgerQuery(
        "SELECT * FROM gacha_pull_history WHERE player_uuid = ? ORDER BY rowid DESC LIMIT 1",
        [uuid1]
      );
      ctx.note(`B279-1 history before=${before} after=${after} latest=${JSON.stringify(latest[0] ?? null).slice(0, 400)}`);
      return `history rows ${before}->${after} (+${after - before}) | ${summaryLine}`;
    }, 120_000);

    // B-279 D1 最小追記: A-5 管理コマンドの負対照。evidence なしでは破棄されず ERR が返ることだけを見る
    // （厳密コードは S2 の引数解析経路に依存するため、設計書指定の EMPTY_EVIDENCE には固定しない）。
    await ctx.step("B279-2 管理復旧コマンド負対照: evidence 空の discard-corrupt-session は ERR", async () => {
      const line = await rconErr(
        `gacha admin ledger discard-corrupt-session ${uuid1}`,
        /^ERR\b/,
        "discard-corrupt-session without evidence"
      );
      return line.slice(0, 160);
    }, 60_000);
  } finally {
    try {
      if (luckOn) { await rcon("slot luck off").catch(() => {}); }
    } catch {
      // ignore
    }
    for (const [bot, uuid] of [[bot1, uuid1], [bot2, uuid2]]) {
      try {
        if (bot && bot.currentWindow) bot.closeWindow(bot.currentWindow);
      } catch {
        // ignore
      }
      try {
        if (uuid) await pityReset(uuid, "ALL");
      } catch (err) {
        ctx.note(`cleanup pity reset ${uuid}: ${String(err.message || err).slice(0, 160)}`);
      }
      try {
        if (bot) await rcon(`clear ${bot.username}`);
      } catch {
        // ignore
      }
      try {
        if (bot) await rcon(`effect clear ${bot.username} minecraft:levitation`);
      } catch {
        // ignore
      }
    }
    try {
      // 地上アリーナ清掃の西端は DARK_ROOM_WAIT.x 依存にすると屋根真上へ移った待機地点から始まってしまうため、
      // buildArena の forceload add と同じ西端式で地上全域を覆う（高空の暗室・待機足場は次行以降で自動追随する）。
      await rcon(
        `fill ${Math.min(AX - 16, DARK_ROOM.x0 - 2)} ${AY - 1} ${AZ - 14} ${AX + 40} ${AY + 7} ${AZ + 40} minecraft:air`
      );
      await rcon(`fill ${DARK_ROOM.x0 - 1} ${DARK_ROOM.floorY - 1} ${DARK_ROOM.z0 - 1} ${DARK_ROOM.x1 + 1} ${DARK_ROOM.topY} ${DARK_ROOM.z1 + 1} minecraft:air`);
      await rcon(`fill ${DARK_ROOM_WAIT.x - 1} ${DARK_ROOM_WAIT.y - 2} ${DARK_ROOM_WAIT.z - 1} ${DARK_ROOM_WAIT.x + 1} ${DARK_ROOM_WAIT.y + 2} ${DARK_ROOM_WAIT.z + 1} minecraft:air`);
      await rcon(
        `forceload remove ${Math.min(AX - 16, DARK_ROOM.x0 - 2)} ${AZ - 14} ${Math.max(AX + 40, DARK_ROOM.x1 + 2)} ${Math.max(AZ + 40, DARK_ROOM.z1 + 2)}`
      );
    } catch {
      // ignore arena cleanup
    }
    for (const bot of [bot1, bot2]) {
      if (bot) {
        try {
          bot.quit("b248 done");
        } catch {
          // ignore
        }
      }
    }
  }
}
