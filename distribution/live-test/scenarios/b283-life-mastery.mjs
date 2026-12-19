// B-283 (B-251 Wave C): 生活職エンドゲーム（達人マスタリー M1〜M10・達人図鑑）の2-Botライブ検証。
// Bots: fugubot1 & fugubot2 only (human OP names forbidden).
//
// 前提 / 検証導線（B-283計画書 §2 が正本。サーバー仕様は C1 レーン実装に固定）:
// - configSwaps は使わない（精錬クラフト・/lifeadmin 追加コマンドは既存ゲートに依存しない）。
// - life.db は検証スロットの plugins/FuguLife/life.db（b268 と同じ検出方法）。既存23テーブル＋
//   6トリガは不変、新規4テーブル（life_mastery_progress / life_mastery_ledger /
//   life_weekly_trials / life_mastery_collection）が追加される。
// - /lifeadmin 追加サブコマンド（権限 fugu.life.admin、出力形式は計画書で固定）:
//   mastery（7職 m/xp/proof＋week＋今週trialsを1行）/ setmasteryxp（整合シード・台帳なし・
//   rank>=8 で図鑑slot3解禁）/ grantxp（Lv100限定のJOB_XP台帳1件）/ resetmastery（4新テーブル削除）/
//   setmain（メイン職を最大2職へ設定）/ giveprep（PDC付きボス加工品付与）。
//   非同期DB系コマンドの完了メッセージは RCON応答＋サーバログの合算で確認し、状態は
//   life.db / lifeadmin 出力のポーリングで確定する（b268 setlevel の流儀）。
// - Lv100後の精錬は作業台クラフト（生残滓＋石炭→精錬残滓、b268 ヘルパー流用）。
//   非メイン時は base 8XP→8蓄積、メイン時は +20% と xp_carry が乗るため加算値は
//   ハードコードせず /lifeadmin status の totalXp 差分と台帳を突き合わせる。
// - 終了時 finally で resetmastery・インベントリ/プラットフォーム/クラフト窓の片付けを行う。
//   検証スロットの原状復元（DB/設定バイト一致）は外側手順（指揮官）が行う。

import { spawnSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";

export const budgetMs = 10 * 60 * 1000;

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";

// LifeJobKey stable ids (ordinal == stableId) and mastery output order.
const JOB = { MINER: 0, HARVESTER_CHEF: 1, ANGLER: 2, BLACKSMITH: 3, ALCHEMIST: 4, ARCHITECT: 5, EXPLORER: 6 };
const JOB_KEYS = ["MINER", "HARVESTER_CHEF", "ANGLER", "BLACKSMITH", "ALCHEMIST", "ARCHITECT", "EXPLORER"];
const TOTAL_XP_LV100 = 340_915; // LifeXpCurve.TOTAL_XP_LV1_TO_LV100（setlevel 100 の total_xp）

const EXISTING_TABLES = [
  "life_profiles", "life_job_progress", "life_free_switch_usage",
  "life_daily_quest_sets", "life_daily_quests", "life_quest_claim_acceptances",
  "life_quest_bonus_reservations", "life_activity_parents",
  "life_activity_branch_reservations", "life_activity_branch_claims",
  "life_first_discovery_chunks", "life_pending_switches", "life_payout_outbox",
  "life_unsent_switch_blocks", "life_tx_phase_evidence", "life_request_journal",
  "life_clock_state", "life_boot_epochs", "life_consent_safety_revocations",
  "life_audit_log", "mock_fence_registry", "mock_ledger_entries", "mock_absent_proofs",
];
const EXISTING_TRIGGERS = [
  "trg_life_clock_no_regress", "trg_life_clock_no_delete", "trg_life_clock_no_regress_insert",
  "trg_life_boot_epochs_no_regress", "trg_life_boot_epochs_no_delete", "trg_life_boot_epochs_no_update",
];
const NEW_TABLES = ["life_mastery_progress", "life_mastery_ledger", "life_weekly_trials", "life_mastery_collection"];

const PDC_REFINED = "fugu_bosslife:refined_id";
const PDC_TOOL_ID = "fugu_bosslife:tool_id";
const PDC_POTION_KIND = "fugupotions:kind";
const PDC_DISH = "fugu_cooking:dish_id";
const PDC_BOSS_PREP = "fugu_bosslife:boss_prep_item";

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

// Read-only SQLite query via python (same pattern as b245c-life.mjs / b268).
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
  const py = path.join(os.tmpdir(), `fugu-b283-sql-${process.pid}.py`);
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

function rankForXp(xp) {
  return xp >= 250_000 ? 10 : Math.floor(xp / 25_000);
}

export async function run(ctx) {
  const serverHome = process.env.FUGU_SERVER;
  assertVerify(serverHome);
  const lifeDb = path.join(serverHome, "plugins", "FuguLife", "life.db");
  const uuid1 = botUuid(BOT1);
  const uuid2 = botUuid(BOT2);
  const uuidOf = (name) => (name === BOT1 ? uuid1 : uuid2);

  const bots = {};
  const msgLogs = new Map();
  let platform = null;
  let forceload = null;
  let placeSeq = 1;
  let cleanupHandlers = [];
  let originalMains = {}; // player -> main job key names before this scenario

  async function rcon(command) {
    return strip(await ctx.rcon.command(command));
  }

  function lQuery(sql, params = []) {
    return sqlJson(lifeDb, sql, params);
  }

  function scalar(sql, params = []) {
    const row = lQuery(sql, params)[0];
    if (!row) return null;
    const value = row.c ?? Object.values(row)[0];
    return value === undefined ? null : Number(value);
  }

  // ---- message log / wait helpers (b268 pattern, trimmed) ----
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
    const onMsg = (msg) => pushText(msg);
    const onJsonMsg = (jsonMsg) => {
      try {
        pushText(extractComponentText(jsonMsg));
      } catch {
        // ignore malformed message
      }
    };
    bot.on("messagestr", onMsg);
    bot.on("message", onJsonMsg);
    bot.on("actionBar", onJsonMsg);
    msgLogs.set(bot.username, entries);
    cleanupHandlers.push(() => {
      bot.removeListener("messagestr", onMsg);
      bot.removeListener("message", onJsonMsg);
      bot.removeListener("actionBar", onJsonMsg);
    });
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

  // ---- item PDC reads (b268 readItemPdcKey / inventoryHasPdc pattern) ----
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

  async function inventoryPdcOutputs(bot, pdcKey) {
    const stacks = bot.inventory.items().filter(Boolean);
    const outs = [];
    const seen = [];
    for (const name of [...new Set(stacks.map((s) => s.name))]) {
      const out = await readItemPdcKey(bot.username, name, pdcKey);
      outs.push(out);
      seen.push(`${name}:${out.slice(0, 160)}`);
    }
    for (const stack of stacks) {
      const nbtSlot = nbtSlotForMineflayerSlot(stack.slot);
      if (nbtSlot === null) continue;
      const out = await rcon(
        `data get entity ${bot.username} Inventory[{Slot:${nbtSlot}b}].components."minecraft:custom_data".PublicBukkitValues."${pdcKey}"`
      );
      outs.push(out);
      seen.push(`slot${stack.slot}/${stack.name}:${out.slice(0, 160)}`);
    }
    return { outs, last: seen.join(" | ") };
  }

  async function inventoryHasPdc(bot, pdcKey, expectedId) {
    const { outs, last } = await inventoryPdcOutputs(bot, pdcKey);
    return { found: outs.some((o) => o.includes(expectedId)), last };
  }

  // boss_prep_item は Byte 1 のため、値末尾（"1b" または "1"）で判定する。
  async function inventoryHasBossPrepByte(bot) {
    const { outs, last } = await inventoryPdcOutputs(bot, PDC_BOSS_PREP);
    const found = outs.some((o) => /(^|[:\s])1b?\s*$/.test(String(o).trim()));
    return { found, last };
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
    throw new Error("no clear air spot found for b283 platform");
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

  // ---- /lifeadmin status / mastery parsing ----
  function parseLifeStatus(line) {
    const s = strip(line);
    if (!s.includes("lifeadmin status")) {
      throw new Error(`unexpected lifeadmin status output: ${s.slice(0, 300)}`);
    }
    const mainMatch = s.match(/main=([A-Za-z_,]+)/);
    const mainJobs = mainMatch && mainMatch[1] !== "none" ? mainMatch[1].split(",").filter(Boolean) : [];
    const jobs = {};
    for (const key of JOB_KEYS) {
      const m = s.match(new RegExp(`\\b${key} lv=(\\d+) xp=(\\d+)`));
      if (m) jobs[key] = { level: Number(m[1]), xp: Number(m[2]) };
    }
    return { raw: s, mainJobs, jobs };
  }

  async function lifeStatus(playerName) {
    return parseLifeStatus(await rcon(`lifeadmin status ${playerName}`));
  }

  function parseMastery(line) {
    const s = strip(line);
    if (!s.includes("lifeadmin mastery")) {
      throw new Error(`unexpected lifeadmin mastery output: ${s.slice(0, 300)}`);
    }
    const weekMatch = s.match(/\bweek=(\d{4}-\d{2}-\d{2})\b/);
    if (!weekMatch) throw new Error(`lifeadmin mastery lacks week=YYYY-MM-DD: ${s.slice(0, 300)}`);
    const week = weekMatch[1];
    const jobs = {};
    let lastIdx = -1;
    for (const key of JOB_KEYS) {
      const m = s.match(new RegExp(`\\b${key} m=(\\d+) xp=(\\d+) proof=(\\d+)`));
      if (!m) throw new Error(`lifeadmin mastery lacks ${key} m/xp/proof: ${s.slice(0, 400)}`);
      const idx = s.indexOf(`${key} m=`);
      if (idx <= lastIdx) throw new Error(`lifeadmin mastery job order broken at ${key}: ${s.slice(0, 400)}`);
      lastIdx = idx;
      jobs[key] = { m: Number(m[1]), xp: Number(m[2]), proof: Number(m[3]) };
    }
    const trialsMatch = s.match(/\btrials=(\S+)/);
    if (!trialsMatch) throw new Error(`lifeadmin mastery lacks trials=: ${s.slice(0, 400)}`);
    const trialsRaw = trialsMatch[1];
    const trials =
      trialsRaw === "none"
        ? []
        : trialsRaw.split(",").filter(Boolean).map((entry) => {
            const parts = entry.split(":");
            if (parts.length !== 4) {
              throw new Error(`lifeadmin mastery trials entry malformed (${entry}): ${s.slice(0, 400)}`);
            }
            const [job, choice, status, progress] = parts;
            if (!JOB_KEYS.includes(job)) throw new Error(`trials entry bad job (${entry}): ${s.slice(0, 400)}`);
            if (!["NONE", "BOSS_ITEM", "JOB_XP"].includes(choice)) {
              throw new Error(`trials entry bad choice (${entry}): ${s.slice(0, 400)}`);
            }
            if (!["ACTIVE", "COMPLETED", "CLAIMED"].includes(status)) {
              throw new Error(`trials entry bad status (${entry}): ${s.slice(0, 400)}`);
            }
            if (!/^\d+$/.test(progress)) throw new Error(`trials entry bad progress (${entry}): ${s.slice(0, 400)}`);
            return { job, choice, status, progress: Number(progress) };
          });
    return { raw: s, week, jobs, trialsRaw, trials };
  }

  async function lifeMastery(playerName) {
    return parseMastery(await rcon(`lifeadmin mastery ${playerName}`));
  }

  function assertMasteryJob(parsed, key, expM, expXp, expProof) {
    const cur = parsed.jobs[key];
    if (!cur) throw new Error(`mastery parse missing ${key}: ${parsed.raw.slice(0, 400)}`);
    if (cur.m !== expM || cur.xp !== expXp || (expProof !== undefined && cur.proof !== expProof)) {
      throw new Error(
        `mastery ${key} mismatch: got m=${cur.m} xp=${cur.xp} proof=${cur.proof}, expected m=${expM} xp=${expXp}` +
          `${expProof !== undefined ? ` proof=${expProof}` : ""} raw=${parsed.raw.slice(0, 400)}`
      );
    }
  }

  function assertWeekIsMonday(week) {
    const dow = new Date(`${week}T00:00:00Z`).getUTCDay();
    if (dow !== 1) throw new Error(`mastery week=${week} is not a Monday (getUTCDay=${dow})`);
  }

  // ---- async /lifeadmin output capture: RCON応答＋サーバログ合算（b268 setlevel の補強） ----
  function logMark() {
    try {
      return typeof ctx.log?.length === "function" ? ctx.log.length() : 0;
    } catch {
      return 0;
    }
  }

  function logSince(mark) {
    try {
      return strip(ctx.log.textSince(mark));
    } catch {
      return "";
    }
  }

  async function adminCapture(command) {
    const mark = logMark();
    const out = await rcon(command);
    return { out, mark, combined: () => `${out}\n${logSince(mark)}` };
  }

  async function expectAdminOutput(cap, pattern, label, timeoutMs = 12_000) {
    return until(
      label,
      () => {
        const m = cap.combined().match(pattern);
        return m ? m[0] : null;
      },
      timeoutMs,
      250
    );
  }

  // ---- DB row helpers (read-only) ----
  function jobRow(uuid, jobId) {
    return (
      lQuery(
        "SELECT level, xp_in_level, total_xp, xp_carry_rem FROM life_job_progress WHERE player_uuid=? AND job_id=?",
        [uuid, jobId]
      )[0] || null
    );
  }

  function profileRow(uuid) {
    return (
      lQuery(
        "SELECT main_job_0, main_job_1, state_version, main_jobs_version FROM life_profiles WHERE player_uuid=?",
        [uuid]
      )[0] || null
    );
  }

  function masteryRow(uuid, jobId) {
    return (
      lQuery(
        "SELECT mastery_xp, mastery_rank, proof_count FROM life_mastery_progress WHERE player_uuid=? AND job_id=?",
        [uuid, jobId]
      )[0] || null
    );
  }

  function ledgerRows(uuid, jobId) {
    return lQuery(
      "SELECT ledger_id, entry_kind, source_key, week_key, earned_job_xp, mastery_xp_delta, proof_delta " +
        "FROM life_mastery_ledger WHERE player_uuid=? AND job_id=? ORDER BY ledger_id",
      [uuid, jobId]
    );
  }

  function newTableCount(uuid, table) {
    return scalar(`SELECT COUNT(*) AS c FROM ${table} WHERE player_uuid=?`, [uuid]);
  }

  function outboxCount(uuid) {
    return scalar("SELECT COUNT(*) AS c FROM life_payout_outbox WHERE player_uuid=?", [uuid]);
  }

  function assertNewTablesZero(uuid, label) {
    for (const table of NEW_TABLES) {
      const c = newTableCount(uuid, table);
      if (c !== 0) throw new Error(`${label}: ${table} rows for ${uuid} = ${c} (expected 0)`);
    }
  }

  // ---- /lifeadmin mutating helpers ----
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

  async function setMain(playerName, jobKeys) {
    const uuid = uuidOf(playerName);
    const sorted = [...jobKeys].sort((a, b) => JOB[a] - JOB[b]);
    const cap = await adminCapture(`lifeadmin setmain ${playerName} ${jobKeys.join(" ")}`);
    ctx.note(`setmain ${playerName} ${jobKeys.join(" ")} rcon: ${cap.out.slice(0, 200)}`);
    await expectAdminOutput(
      cap,
      new RegExp(`lifeadmin setmain player=${playerName} mains=${sorted.join(",")}\\s*完了`),
      `setmain ${playerName} ${sorted.join(",")} completion message`
    );
    return until(
      `setmain ${playerName} DB mains=${sorted.join(",")}`,
      () => {
        const p = profileRow(uuid);
        if (!p) return null;
        const got = [p.main_job_0, p.main_job_1].filter((v) => v !== null && v !== undefined).map(Number);
        const want = sorted.map((k) => JOB[k]);
        return JSON.stringify(got) === JSON.stringify(want) ? p : null;
      },
      15_000,
      300
    );
  }

  async function resetMastery(playerName) {
    const uuid = uuidOf(playerName);
    const cap = await adminCapture(`lifeadmin resetmastery ${playerName}`);
    ctx.note(`resetmastery ${playerName} rcon: ${cap.out.slice(0, 200)}`);
    await expectAdminOutput(
      cap,
      new RegExp(`lifeadmin resetmastery player=${playerName}\\s*完了`),
      `resetmastery ${playerName} completion message`
    );
    await until(
      `resetmastery ${playerName} new tables zero`,
      () => NEW_TABLES.every((t) => newTableCount(uuid, t) === 0),
      15_000,
      300
    );
  }

  async function setMasteryXp(playerName, jobKey, xp) {
    const uuid = uuidOf(playerName);
    const jobId = JOB[jobKey];
    const rank = rankForXp(xp);
    const cap = await adminCapture(`lifeadmin setmasteryxp ${playerName} ${jobKey} ${xp}`);
    ctx.note(`setmasteryxp ${playerName} ${jobKey} ${xp} rcon: ${cap.out.slice(0, 200)}`);
    await expectAdminOutput(
      cap,
      new RegExp(`lifeadmin setmasteryxp player=${playerName} job=${jobKey} xp=${xp} rank=${rank}\\s*完了`),
      `setmasteryxp ${playerName} ${jobKey} xp=${xp} completion message`
    );
    return until(
      `setmasteryxp ${playerName} ${jobKey} xp=${xp} DB`,
      () => {
        const m = masteryRow(uuid, jobId);
        return m && Number(m.mastery_xp) === xp && Number(m.mastery_rank) === rank ? m : null;
      },
      15_000,
      300
    );
  }

  // ---- crafting-table window helpers (b268 pattern) ----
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

  // 生残滓（chogath）+ 石炭 → 精錬残滓 の実クラフト1回（b268 step3 の陽性系）。
  async function refineChogathOnce(bot, label) {
    const tablePos = { x: platform.cx + 3, y: platform.y, z: platform.cz };
    const standPos = { x: tablePos.x + 0.5, y: platform.y, z: tablePos.z + 1.5 };
    await rcon(`clear ${bot.username}`);
    await ctx.sleep(200);
    const giveOut = await rcon(`lifeadmin giveboss ${bot.username} chogath raw 1`);
    if (!giveOut.includes("付与しました")) {
      throw new Error(`${label}: lifeadmin giveboss raw failed: ${giveOut.slice(0, 300)}`);
    }
    await rcon(`give ${bot.username} minecraft:coal 1`);
    await until(`${label} raw residue+coal in inventory`, () => totalInventoryCount(bot) >= 2, 6_000, 120);
    await openCraftWindow(bot, tablePos, standPos);
    await placeTwoIntoGrid(bot, "amethyst_shard", "coal");
    await until(
      `${label} refined result in crafting result slot`,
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
      throw new Error(`${label}: refined residue PDC missing after crafting: ${refined.last.slice(0, 500)}`);
    }
  }

  async function collectChatBurst(bot, commandText, settleMs = 1_500) {
    const lines = [];
    const onMsg = (msg) => {
      const s = strip(msg);
      if (s) lines.push(s);
    };
    bot.on("messagestr", onMsg);
    try {
      bot.chat(commandText);
      await ctx.sleep(settleMs);
    } finally {
      bot.removeListener("messagestr", onMsg);
    }
    return lines;
  }

  try {
    await ctx.step("1. スキーマ/初期状態（23+4テーブル・6トリガ・DDL不変・両ボットmasteryゼロ）", async () => {
      const pluginsOut = strip(await ctx.rcon.command("plugins"));
      if (!pluginsOut.includes("FuguLife")) {
        throw new Error(`expected FuguLife in plugins output: ${pluginsOut.slice(0, 600)}`);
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

      // FuguLife SPI is live (b268 probe): status must parse for both bots.
      for (const name of [BOT1, BOT2]) {
        const probe = await lifeStatus(name);
        for (const key of JOB_KEYS) {
          if (!probe.jobs[key]) throw new Error(`lifeadmin status missing job ${key} for ${name}: ${probe.raw}`);
        }
        originalMains[name] = probe.mainJobs;
      }
      ctx.note(`original mains: ${BOT1}=[${originalMains[BOT1].join(",")}] ${BOT2}=[${originalMains[BOT2].join(",")}]`);

      // Isolated platform + crafting table for the refine steps (b268 pattern).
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
      await rcon(`setblock ${platform.cx + 3} ${platform.y} ${platform.cz} minecraft:crafting_table`);
      await tpBot(bots[BOT1], platform.cx + 0.5, platform.y, platform.cz + 0.5);
      await tpBot(bots[BOT2], platform.cx + 2.5, platform.y, platform.cz + 0.5);

      if (!fs.existsSync(lifeDb)) throw new Error(`missing life.db at ${lifeDb}`);

      // 2回連続実行・前回失敗/中断にも耐える初期化（両Bot join済みが前提）:
      // resetmastery は新規4テーブルしか消さないため、前回残ったLv100/total_xp・メイン職を
      // 明示的に初期化してから初期状態検証へ進む。順序: resetmastery両Bot → 全7職 setlevel 1
      // （setLevel ヘルパーが status でレベル確認）→ 全職 Lv1/total_xp=0 を status で確認。
      // setlevel はオンライン対象のみだが両Botはjoin済み。現メイン職が残っていても
      // adminSetJobLevel がスキルスロット整合を内部で是正する。
      await resetMastery(BOT1);
      await resetMastery(BOT2);
      for (const name of [BOT1, BOT2]) {
        for (const key of JOB_KEYS) {
          await setLevel(name, key, 1);
        }
        await until(
          `step1 init ${name} all jobs Lv1-clean`,
          async () => {
            const st = await lifeStatus(name);
            return JOB_KEYS.every((key) => {
              const cur = st.jobs[key];
              return cur && cur.level === 1 && cur.xp === 0;
            })
              ? st
              : null;
          },
          15_000,
          300
        );
        ctx.note(`step1 init ${name}: resetmastery + all 7 jobs setlevel=1 (lv=1 xp=0)`);
      }

      // Require a clean zero mastery parse after the re-run-safe initialisation above.
      for (const name of [BOT1, BOT2]) {
        const mo = await lifeMastery(name);
        assertWeekIsMonday(mo.week);
        for (const key of JOB_KEYS) assertMasteryJob(mo, key, 0, 0, 0);
        if (mo.trialsRaw !== "none" || mo.trials.length !== 0) {
          throw new Error(`${name} initial trials must be none, got trials=${mo.trialsRaw} raw=${mo.raw.slice(0, 400)}`);
        }
        ctx.note(`${name} mastery initial: week=${mo.week} trials=none`);
      }
      assertNewTablesZero(uuid1, "step1 initial");
      assertNewTablesZero(uuid2, "step1 initial");

      // Schema: existing 23 tables + 4 new tables present; exactly the 6 existing triggers.
      const tableNames = new Set(lQuery("SELECT name FROM sqlite_master WHERE type='table'").map((r) => r.name));
      for (const t of [...EXISTING_TABLES, ...NEW_TABLES]) {
        if (!tableNames.has(t)) throw new Error(`life.db missing table ${t} (present=${tableNames.size})`);
      }
      const triggerNames = lQuery("SELECT name FROM sqlite_master WHERE type='trigger' ORDER BY name").map((r) => r.name);
      if (JSON.stringify(triggerNames) !== JSON.stringify([...EXISTING_TRIGGERS].sort())) {
        throw new Error(`life.db triggers differ from existing 6: got=[${triggerNames.join(",")}]`);
      }

      // Existing DDL invariant: life_job_progress CHECK / level range unchanged...
      const jobDdl = String(
        lQuery("SELECT sql AS c FROM sqlite_master WHERE type='table' AND name='life_job_progress'")[0]?.c ?? ""
      );
      if (!jobDdl.includes("level BETWEEN 1 AND 100")) {
        throw new Error(`life_job_progress DDL lost level range CHECK: ${jobDdl.slice(0, 400)}`);
      }
      // ...and the MINER row reset to Lv1 by the step1 initialisation above is Lv1 / 0 XP
      // (the row must exist after setlevel, so absence is a failure).
      const jp1 = jobRow(uuid1, JOB.MINER);
      if (!jp1 || Number(jp1.level) !== 1 || Number(jp1.xp_in_level) !== 0 || Number(jp1.total_xp) !== 0) {
        throw new Error(`initial MINER job row not Lv1-clean: ${JSON.stringify(jp1)}`);
      }

      // New-table columns (PRAGMA) pin the B-283 §2.4 contracts.
      const expectCols = {
        life_mastery_progress: ["mastery_xp", "mastery_rank", "proof_count"],
        life_mastery_ledger: ["entry_kind", "source_key", "week_key", "earned_job_xp", "mastery_xp_delta", "proof_delta"],
        life_weekly_trials: ["choice", "status", "progress_xp"],
        life_mastery_collection: ["slot", "entry_kind"],
      };
      for (const [table, cols] of Object.entries(expectCols)) {
        const have = new Set(lQuery(`PRAGMA table_info(${table})`).map((r) => r.name));
        for (const c of cols) {
          if (!have.has(c)) throw new Error(`${table} missing column ${c} (have=[${[...have].join(",")}])`);
        }
      }
      const masteryDdl = String(
        lQuery("SELECT sql AS c FROM sqlite_master WHERE type='table' AND name='life_mastery_progress'")[0]?.c ?? ""
      );
      if (!masteryDdl.includes("mastery_rank") || !masteryDdl.includes("CASE") || !masteryDdl.includes("250000")) {
        throw new Error(`life_mastery_progress DDL lacks rank CASE contract: ${masteryDdl.slice(0, 400)}`);
      }

      return `tables=27 present triggers=6 unchanged DDL ok; both bots mastery all-zero week=${(await lifeMastery(BOT1)).week}`;
    }, 180_000);

    await ctx.step("2. Lv100後の1:1蓄積（非メイン精錬 base8 → mastery8・コインなし）", async () => {
      const bot = bots[BOT1];
      await setLevel(BOT1, "MINER", 100);
      // ANGLER を単独メインにして MINER を非メインにする（Lv25以上にしてメイン割当条件を満たす）。
      await setLevel(BOT1, "ANGLER", 25);
      await setMain(BOT1, ["ANGLER"]);
      const stMain = await lifeStatus(BOT1);
      if (!stMain.mainJobs.includes("ANGLER") || stMain.mainJobs.includes("MINER")) {
        throw new Error(`setmain ANGLER not reflected in status: main=[${stMain.mainJobs.join(",")}] raw=${stMain.raw.slice(0, 300)}`);
      }

      const st0 = await lifeStatus(BOT1);
      const baseTotal = st0.jobs.MINER.xp;
      if (baseTotal !== TOTAL_XP_LV100) {
        throw new Error(`setlevel MINER 100 totalXp=${baseTotal} (expected ${TOTAL_XP_LV100} right after setlevel)`);
      }
      const outboxBefore = outboxCount(uuid1);
      const ledgerBefore = ledgerRows(uuid1, JOB.MINER).length;
      if (ledgerBefore !== 0) throw new Error(`pre-refine MINER ledger rows=${ledgerBefore} (expected 0 after step1 reset)`);

      await refineChogathOnce(bot, "step2 non-main refine");

      const settled = await until(
        "step2 DB job/mastery/ledger",
        () => {
          const jp = jobRow(uuid1, JOB.MINER);
          const m = masteryRow(uuid1, JOB.MINER);
          const led = ledgerRows(uuid1, JOB.MINER);
          if (
            jp &&
            Number(jp.level) === 100 &&
            Number(jp.xp_in_level) === 0 &&
            Number(jp.total_xp) === TOTAL_XP_LV100 + 8 &&
            Number(jp.xp_carry_rem) === 0 &&
            m &&
            Number(m.mastery_xp) === 8 &&
            Number(m.mastery_rank) === 0 &&
            Number(m.proof_count) === 0 &&
            led.length === 1 &&
            led[0].entry_kind === "JOB_XP" &&
            Number(led[0].earned_job_xp) === 8 &&
            Number(led[0].mastery_xp_delta) === 8 &&
            Number(led[0].proof_delta) === 0
          ) {
            return { jp, m, led };
          }
          return null;
        },
        25_000,
        400
      );
      const row = settled.led[0];
      if (!String(row.source_key).startsWith("job_xp:")) {
        throw new Error(`step2 ledger source_key must start job_xp:, got ${row.source_key}`);
      }
      const outboxAfter = outboxCount(uuid1);
      if (outboxAfter !== outboxBefore) {
        throw new Error(`step2 payout outbox grew ${outboxBefore}->${outboxAfter} (Lv100 refine must mint no coin)`);
      }
      const mo = await lifeMastery(BOT1);
      assertMasteryJob(mo, "MINER", 0, 8, 0);
      if (row.week_key !== mo.week) {
        throw new Error(`step2 ledger week_key=${row.week_key} != mastery week=${mo.week}`);
      }
      return `non-main refine: MINER total_xp=${TOTAL_XP_LV100}+8 mastery_xp=8 rank=0 ledger=1(JOB_XP 8/8/0) outbox delta=0`;
    }, 150_000);

    await ctx.step("3. メイン職でも1:1（status totalXp差分=Δ が mastery増分・台帳と一致）", async () => {
      const bot = bots[BOT1];
      const st0 = await lifeStatus(BOT1);
      const baseTotal = st0.jobs.MINER.xp;
      const mBefore = masteryRow(uuid1, JOB.MINER);
      const masteryBefore = mBefore ? Number(mBefore.mastery_xp) : 0;
      const ledgerBefore = ledgerRows(uuid1, JOB.MINER).length;
      const outboxBefore = outboxCount(uuid1);

      await setMain(BOT1, ["MINER"]);
      const stMain = await lifeStatus(BOT1);
      if (!stMain.mainJobs.includes("MINER")) {
        throw new Error(`setmain MINER not reflected in status: main=[${stMain.mainJobs.join(",")}]`);
      }
      const baseAfterMain = stMain.jobs.MINER.xp;
      if (baseAfterMain !== baseTotal) {
        throw new Error(`totalXp moved across setmain alone: before=${baseTotal} after=${baseAfterMain}`);
      }

      await refineChogathOnce(bot, "step3 main refine");

      const hit = await until(
        "step3 delta/mastery/ledger agreement",
        async () => {
          const st = await lifeStatus(BOT1);
          const cur = st.jobs.MINER;
          if (!cur) throw new Error(`status lacks MINER: ${st.raw}`);
          const delta = cur.xp - baseTotal;
          if (delta <= 0) return null;
          const m = masteryRow(uuid1, JOB.MINER);
          const led = ledgerRows(uuid1, JOB.MINER);
          if (!m || led.length !== ledgerBefore + 1) return null;
          const last = led[led.length - 1];
          if (
            Number(m.mastery_xp) - masteryBefore === delta &&
            Number(last.earned_job_xp) === delta &&
            Number(last.mastery_xp_delta) === delta
          ) {
            return { st, delta, m, last };
          }
          return null;
        },
        25_000,
        400
      );
      if (Number(hit.last.proof_delta) !== 0 || hit.last.entry_kind !== "JOB_XP") {
        throw new Error(`step3 ledger last row mismatch: kind=${hit.last.entry_kind} proof=${hit.last.proof_delta} row=${JSON.stringify(hit.last)}`);
      }
      if (!String(hit.last.source_key).startsWith("job_xp:")) {
        throw new Error(`step3 ledger source_key must start job_xp:, got ${hit.last.source_key}`);
      }
      const jp = jobRow(uuid1, JOB.MINER);
      if (!jp || Number(jp.level) !== 100 || Number(jp.xp_in_level) !== 0 || Number(jp.total_xp) !== baseTotal + hit.delta) {
        throw new Error(`step3 job progress mismatch: ${JSON.stringify(jp)} expectedTotal=${baseTotal + hit.delta}`);
      }
      const outboxAfter = outboxCount(uuid1);
      if (outboxAfter !== outboxBefore) {
        throw new Error(`step3 payout outbox grew ${outboxBefore}->${outboxAfter} (main refine must mint no coin)`);
      }
      const mo = await lifeMastery(BOT1);
      assertMasteryJob(mo, "MINER", rankForXp(Number(hit.m.mastery_xp)), Number(hit.m.mastery_xp), 0);
      return `main refine: totalXp +${hit.delta} == mastery +${Number(hit.m.mastery_xp) - masteryBefore} == ledger earned/delta ${hit.last.earned_job_xp}/${hit.last.mastery_xp_delta}; outbox delta=0`;
    }, 150_000);

    await ctx.step("4. マスタリー境界/adminシード（rank境界・slot3解禁・台帳不変）", async () => {
      const ledgerBefore = ledgerRows(uuid1, JOB.MINER).length;
      const cases = [
        [24_999, 0],
        [25_000, 1],
        [50_000, 2],
        [125_000, 5],
        [200_000, 8],
        [250_000, 10],
      ];
      for (const [xp, rank] of cases) {
        await setMasteryXp(BOT1, "MINER", xp);
        const m = masteryRow(uuid1, JOB.MINER);
        if (!m || Number(m.mastery_xp) !== xp || Number(m.mastery_rank) !== rank || Number(m.mastery_rank) !== rankForXp(xp)) {
          throw new Error(`setmasteryxp ${xp}: DB row=${JSON.stringify(m)} expected xp=${xp} rank=${rank}`);
        }
        const mo = await lifeMastery(BOT1);
        assertMasteryJob(mo, "MINER", rank, xp, 0);
        const ledgerNow = ledgerRows(uuid1, JOB.MINER).length;
        if (ledgerNow !== ledgerBefore) {
          throw new Error(`setmasteryxp ${xp} must not write ledger: rows ${ledgerBefore}->${ledgerNow}`);
        }
        if (xp >= 200_000) {
          const slot3 = lQuery(
            "SELECT entry_kind FROM life_mastery_collection WHERE player_uuid=? AND job_id=? AND slot=3",
            [uuid1, JOB.MINER]
          )[0];
          if (!slot3 || slot3.entry_kind !== "MASTERY_ITEM") {
            throw new Error(`setmasteryxp ${xp} (rank ${rank}): collection slot3 MASTERY_ITEM missing: ${JSON.stringify(slot3)}`);
          }
        }
        ctx.note(`setmasteryxp MINER xp=${xp} rank=${rank} ok (ledger rows=${ledgerNow})`);
      }
      return "boundaries 24999/25000/50000/125000/200000/250000 -> ranks 0/1/2/5/8/10; slot3 unlocked at M8; ledger unchanged";
    }, 120_000);

    await ctx.step("5. grantxp検証（上限delta0・admin台帳1件・Lv未満拒否）", async () => {
      const before = ledgerRows(uuid1, JOB.MINER);
      const adminBefore = before.filter((r) => String(r.source_key).startsWith("admin_grant:")).length;
      if (adminBefore !== 0) throw new Error(`pre-grantxp admin_grant rows=${adminBefore} (expected 0)`);

      const cap = await adminCapture(`lifeadmin grantxp ${BOT1} MINER 2000`);
      ctx.note(`grantxp MINER 2000 rcon: ${cap.out.slice(0, 200)}`);
      await expectAdminOutput(
        cap,
        new RegExp(`lifeadmin grantxp player=${BOT1} job=MINER xp=2000\\s*完了`),
        "grantxp MINER completion message"
      );

      const granted = await until(
        "grantxp admin ledger row",
        () => {
          const rows = ledgerRows(uuid1, JOB.MINER).filter((r) => String(r.source_key).startsWith("admin_grant:"));
          return rows.length === 1 ? rows[0] : null;
        },
        15_000,
        300
      );
      if (
        granted.entry_kind !== "JOB_XP" ||
        Number(granted.earned_job_xp) !== 2000 ||
        Number(granted.mastery_xp_delta) !== 0 ||
        Number(granted.proof_delta) !== 0
      ) {
        throw new Error(`grantxp ledger row mismatch: ${JSON.stringify(granted)} (expected JOB_XP earned=2000 delta=0 proof=0 at cap)`);
      }
      const m = masteryRow(uuid1, JOB.MINER);
      if (!m || Number(m.mastery_xp) !== 250_000 || Number(m.mastery_rank) !== 10 || Number(m.proof_count) !== 0) {
        throw new Error(`grantxp at cap must keep xp=250000 rank=10 proof=0: ${JSON.stringify(m)}`);
      }
      const mo = await lifeMastery(BOT1);
      assertMasteryJob(mo, "MINER", 10, 250_000, 0);
      assertWeekIsMonday(mo.week);
      if (granted.week_key !== mo.week) {
        throw new Error(`grantxp ledger week_key=${granted.week_key} != mastery week=${mo.week}`);
      }
      if (mo.trialsRaw !== "none") {
        throw new Error(`grantxp must not create trials, got trials=${mo.trialsRaw} raw=${mo.raw.slice(0, 400)}`);
      }

      // Lv<100 職への grantxp は拒否され、台帳・mastery を変えない。
      await setLevel(BOT1, "BLACKSMITH", 1);
      const bsLedgerBefore = ledgerRows(uuid1, JOB.BLACKSMITH).length;
      const rejCap = await adminCapture(`lifeadmin grantxp ${BOT1} BLACKSMITH 2000`);
      ctx.note(`grantxp BLACKSMITH(Lv1) rcon: ${rejCap.out.slice(0, 200)}`);
      const rejCombined = await until(
        "grantxp BLACKSMITH rejection message",
        () => {
          const c = rejCap.combined();
          if (/lifeadmin grantxp player=fugubot1 job=BLACKSMITH xp=2000\s*完了/.test(c)) {
            throw new Error(`grantxp BLACKSMITH Lv1 unexpectedly succeeded: ${c.slice(0, 400)}`);
          }
          return /BLACKSMITH|Lv100|失敗|拒否|必要|レベル/.test(c) ? c : null;
        },
        10_000,
        300
      );
      void rejCombined;
      // 拒否が非同期DBタスク経由の場合でも取りこぼさないよう、最大3秒間台帳件数と
      // 成功文言の不在をポーリング観測してから再確認する。
      const rejObserveUntil = Date.now() + 3_000;
      while (Date.now() < rejObserveUntil) {
        const c = ledgerRows(uuid1, JOB.BLACKSMITH).length;
        if (c !== bsLedgerBefore) {
          throw new Error(`rejected grantxp wrote ledger during observation: BLACKSMITH rows ${bsLedgerBefore}->${c}`);
        }
        if (/lifeadmin grantxp player=fugubot1 job=BLACKSMITH xp=2000\s*完了/.test(rejCap.combined())) {
          throw new Error(
            `grantxp BLACKSMITH Lv1 unexpectedly succeeded during observation: ${rejCap.combined().slice(0, 400)}`
          );
        }
        await ctx.sleep(300);
      }
      const bsLedgerAfter = ledgerRows(uuid1, JOB.BLACKSMITH).length;
      if (bsLedgerAfter !== bsLedgerBefore) {
        throw new Error(`rejected grantxp wrote ledger: BLACKSMITH rows ${bsLedgerBefore}->${bsLedgerAfter}`);
      }
      const bsMastery = masteryRow(uuid1, JOB.BLACKSMITH);
      if (bsMastery && Number(bsMastery.mastery_xp) !== 0) {
        throw new Error(`rejected grantxp moved BLACKSMITH mastery: ${JSON.stringify(bsMastery)}`);
      }
      return "grantxp MINER 2000: admin_grant ledger earned=2000 delta=0 (cap), week match, trials=none; BLACKSMITH Lv1 rejected, ledger unchanged";
    }, 120_000);

    await ctx.step("6. giveprep PDC（tool/potion/dish の本番PDC目印）", async () => {
      const bot = bots[BOT1];
      await rcon(`clear ${BOT1}`);
      await ctx.sleep(300);
      for (const kind of ["tool", "potion", "dish"]) {
        const out = await rcon(`lifeadmin giveprep ${BOT1} ${kind} 1`);
        ctx.note(`giveprep ${kind}: ${out.slice(0, 240)}`);
      }
      const checks = [
        {
          label: "tool",
          material: "iron_ingot",
          run: async () => ({
            pdc: await inventoryHasPdc(bot, PDC_TOOL_ID, "boss_whetstone"),
            desc: `${PDC_TOOL_ID}=boss_whetstone`,
          }),
        },
        {
          label: "potion",
          material: "potion",
          run: async () => ({
            pdc: await inventoryHasPdc(bot, PDC_POTION_KIND, "boss_slayer_guard"),
            desc: `${PDC_POTION_KIND}=boss_slayer_guard`,
          }),
        },
        {
          label: "dish",
          material: "cooked_beef",
          run: async () => ({
            pdc: await inventoryHasPdc(bot, PDC_DISH, "boss_ignis_grill"),
            desc: `${PDC_DISH}=boss_ignis_grill`,
          }),
        },
      ];
      for (const check of checks) {
        const hit = await until(
          `giveprep ${check.label} PDC in inventory`,
          async () => {
            const r = await check.run();
            return r.pdc.found ? r : null;
          },
          12_000,
          300
        );
        if (countItem(bot, check.material) < 1) {
          throw new Error(
            `giveprep ${check.label}: material ${check.material} missing (count=${countItem(bot, check.material)}) pdc=${hit.desc} last=${hit.pdc.last.slice(0, 400)}`
          );
        }
        ctx.note(`giveprep ${check.label} ok: ${check.desc}; last=${hit.pdc.last.slice(0, 200)}`);
      }
      const prepByte = await until(
        "boss_prep_item byte=1 on potion/dish",
        async () => {
          const r = await inventoryHasBossPrepByte(bot);
          return r.found ? r : null;
        },
        12_000,
        300
      );
      void prepByte;
      return "giveprep tool/potion/dish: tool_id/kind/dish_id PDC + boss_prep_item=1(byte) all present with base materials";
    }, 120_000);

    await ctx.step("7. /life動作＋setmain二職（MINER,HARVESTER_CHEF昇順）", async () => {
      for (const [bot, name] of [
        [bots[BOT1], BOT1],
        [bots[BOT2], BOT2],
      ]) {
        const lines = await collectChatBurst(bot, "/life", 1_800);
        const joined = lines.join("\n");
        if (/生活職コマンドの処理に失敗しました|生活職カタログ未設定のため表示できません/.test(joined)) {
          throw new Error(`${name} /life error chat: ${joined.slice(0, 400)}`);
        }
        ctx.note(`${name} /life chat(${lines.length}): ${lines.length ? lines.join(" | ").slice(0, 300) : "(no chat)"}`);
      }

      // HARVESTER_CHEF をLv25以上にして二職メインのスキルスロット整合条件を満たす。
      await setLevel(BOT1, "HARVESTER_CHEF", 25);
      const stMiner = await lifeStatus(BOT1);
      if (stMiner.jobs.MINER.level !== 100) {
        throw new Error(`MINER level drifted before dual setmain: lv=${stMiner.jobs.MINER.level}`);
      }
      await setMain(BOT1, ["MINER", "HARVESTER_CHEF"]);
      const p = profileRow(uuid1);
      if (!p || Number(p.main_job_0) !== JOB.MINER || Number(p.main_job_1) !== JOB.HARVESTER_CHEF) {
        throw new Error(
          `dual setmain DB mismatch: ${JSON.stringify(p)} expected main_job_0=0(MINER) main_job_1=1(HARVESTER_CHEF)`
        );
      }
      const st = await lifeStatus(BOT1);
      if (JSON.stringify(st.mainJobs) !== JSON.stringify(["MINER", "HARVESTER_CHEF"])) {
        throw new Error(`dual setmain status mismatch: main=[${st.mainJobs.join(",")}] raw=${st.raw.slice(0, 300)}`);
      }
      const mo = await lifeMastery(BOT1);
      assertMasteryJob(mo, "MINER", 10, 250_000, 0);
      return "/life ok on both bots (no error chat); setmain MINER,HARVESTER_CHEF -> main_job_0=0 main_job_1=1";
    }, 120_000);

    await ctx.step("8. リセット/非破壊（4新テーブル0行・既存テーブル/トリガ残存）", async () => {
      const minerBefore = jobRow(uuid1, JOB.MINER);
      if (!minerBefore) throw new Error("pre-reset MINER job row missing (earlier steps must have created it)");

      await resetMastery(BOT1);
      await resetMastery(BOT2);
      assertNewTablesZero(uuid1, "step8 reset");
      assertNewTablesZero(uuid2, "step8 reset");

      const tableNames = new Set(lQuery("SELECT name FROM sqlite_master WHERE type='table'").map((r) => r.name));
      for (const t of [...EXISTING_TABLES, ...NEW_TABLES]) {
        if (!tableNames.has(t)) throw new Error(`after reset missing table ${t}`);
      }
      const triggerNames = lQuery("SELECT name FROM sqlite_master WHERE type='trigger' ORDER BY name").map((r) => r.name);
      if (JSON.stringify(triggerNames) !== JSON.stringify([...EXISTING_TRIGGERS].sort())) {
        throw new Error(`after reset triggers differ: got=[${triggerNames.join(",")}]`);
      }
      const minerAfter = jobRow(uuid1, JOB.MINER);
      if (
        !minerAfter ||
        Number(minerAfter.level) !== Number(minerBefore.level) ||
        Number(minerAfter.total_xp) !== Number(minerBefore.total_xp) ||
        Number(minerAfter.xp_in_level) !== Number(minerBefore.xp_in_level)
      ) {
        throw new Error(
          `resetmastery disturbed existing job progress: before=${JSON.stringify(minerBefore)} after=${JSON.stringify(minerAfter)}`
        );
      }
      const mo = await lifeMastery(BOT1);
      for (const key of JOB_KEYS) assertMasteryJob(mo, key, 0, 0, 0);
      if (mo.trialsRaw !== "none") {
        throw new Error(`post-reset trials must be none, got trials=${mo.trialsRaw} raw=${mo.raw.slice(0, 400)}`);
      }
      return "resetmastery both bots: 4 new tables 0 rows; 27 tables + 6 triggers intact; existing MINER progress untouched";
    }, 120_000);
  } finally {
    const note = (label, err) => ctx.note(`${label} cleanup note: ${err && err.message ? err.message : err}`);
    for (const name of [BOT1, BOT2]) {
      try {
        await resetMastery(name);
      } catch (err) {
        note(`resetmastery ${name}`, err);
      }
    }
    for (const name of [BOT1, BOT2]) {
      try {
        if (bots[name]) await closeWindowSafe(bots[name]);
      } catch (err) {
        note(`close window ${name}`, err);
      }
      try {
        await rcon(`clear ${name}`);
        await rcon(`effect clear ${name}`);
      } catch (err) {
        note(`inventory clear ${name}`, err);
      }
    }
    try {
      await clearPlatformArea();
    } catch (err) {
      note("platform clear", err);
    }
    // 元メイン職が非空で現在と異なる場合のみ復元する（空メインへの解除コマンドは無いため、
    // 空だった場合は検証スロットの原状復元に委ねる）。
    for (const name of [BOT1, BOT2]) {
      try {
        const orig = originalMains[name] || [];
        if (orig.length > 0 && bots[name]) {
          const cur = await lifeStatus(name);
          if (JSON.stringify(cur.mainJobs) !== JSON.stringify(orig)) {
            await setMain(name, orig);
          }
        }
      } catch (err) {
        note(`restore mains ${name}`, err);
      }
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
