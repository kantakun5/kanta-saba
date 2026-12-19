// B-245b Slice 3: Fugu Life 2-Bot live verification for the remaining five vanilla jobs
// (農林料理師 HARVESTER_CHEF=1, 漁師 ANGLER=2, 鍛冶職人 BLACKSMITH=3, 建築士 ARCHITECT=5,
// 探検家 EXPLORER=6). verification-fixture=false; no Slice 1/2A/2B regression flow (mining,
// quest claim) is repeated here — Slice 2B (b245b-life-slice2b.mjs) stays the baseline.
//
// Steps:
// 1. Plugins enabled (FuguLife / FuguCombat / FuguEnchantBridge / FuguRpg / FuguFishing;
//    FuguFishing is REQUIRED here because this scenario runs on the baseline server
//    with FuguFishing installed and proves coexistence with it), bots join, startup
//    log contains "Wave 2 Slice 3", FuguLife/config.yml keeps
//    verification-fixture: false and carries an explorer-allowed-worlds UUID,
//    life.db exists with the job tables and 7 job rows for fugubot1.
//    Explorer world UUID precondition: the UUID in the overlay
//    overlays/b245b-life-slice3-fugulife.yml must EQUAL the verification world's
//    UUID. live-test.ps1 does NOT discover or replace that UUID; it only applies
//    the overlay text to the slot config via config-swap. The commander must
//    therefore replace the placeholder UUID in that overlay file BEFORE the run
//    with the fixed verification-world UUID (obtained beforehand from the slot's
//    world/data/paper/metadata.dat or equivalent world metadata). Also,
//    plugins/FuguLife/config.yml must already exist in the slot before the run
//    (with the explorer-allowed-worlds key); the overlay swap edits that existing
//    file and fails if it (or the key) is missing. The scenario itself never
//    writes config directly.
//    Two consecutive runs precondition: between run 1 and run 2 the slot must be
//    fully restored to its pre-run state, including life.db (and the other DB /
//    currency / allocation state the outer harness restores). Without that full
//    restore, parents / outbox rows / quest progress / discovery chunks from
//    run 1 pollute the run-2 baselines.
// 2a. Crop: RCON farmland + wheat[age=7], bot1 digs it -> farm_crop_harvest (700 minor,
//     +5 XP gained (base 10 halved for non-main under B-284), COIN/JOB claims, no RUNE_XP reservation).
// 2b. Log: RCON oak_log, bot1 digs it -> farm_log_break (700 minor, +5 XP gained (base 10 halved), no RUNE_XP).
// 2c. Bamboo: RCON dirt + bamboo column, bot1 digs an upper segment ->
//     farm_bamboo_break (100 minor, +1 XP gained (base 2 halved), RUNE_XP claim present,
//     reserved_rune_xp=0 (floor(1*30/100)=0), so no LifeRuneXpSpi life-xp gain; bamboo is not covered by LifeRuneListener).
// 2d. Livestock: milk a NoAI cow with a bucket (mandatory) -> farm_livestock
//     (1000 minor, +7 XP gained for milk (base 15 halved under B-284; a following
//     observed livestock grant gains 8 XP as the 5,000 xp-carry rem is consumed),
//     RUNE_XP, life-xp +2 = floor(gained*30/100) for gained 7 or 8). Shearing a NoAI
//     sheep and breeding two cows are attempted best-effort afterwards: an observed
//     parent is verified with the full generic checker; absence is noted, not failed
//     (the three kinds share the farm_livestock recording path, unit-tested per kind).
// 3. Fishing: RCON sealed water tank (stone perimeter walls so the placed water
//    cannot flow out, bot1 stands on a stone pillar over the surface), real casts
//    with activateItem (the b248-proven manual
//    bobber/bite helper on this Paper 26.2 + Via + mineflayer stack; bot.fish() is not
//    used because the manual route is the one proven here). A bite alone is NOT
//    success: the reel must actually increase the bot's inventory (any vanilla
//    catch: fish / treasure / junk) before the cast counts, otherwise it re-casts
//    (max 6 casts, each within 60s) -> fish_vanilla_catch
//    (1200 minor, +9 XP gained (base 18 halved), no RUNE_XP; dedicated FuguFishing
//    catches likewise credit halved tier XP with coin unchanged). Step 1 requires FuguFishing to be enabled
//    (baseline coexistence per Slice 3 plan §2.4).
// 4. Crafting: RCON crafting_table + oak_planks/stick, real window clicks (right-click
//    single placement into the shaped 1-2-3 / 5 / 8 grid slots, shift-click take-out,
//    same click style as Slice 2B containers; bot.craft is the fallback only if the
//    manual grid route does not deliver the pickaxe)
//    -> craft_equipment_basic (1500 minor, +10 XP gained (base 20 halved), RUNE_XP, life-xp +3 = floor(10*30/100)).
// 5a/5b. Architect: bot1 player-places stone_bricks on the arena floor ->
//     arch_modern_place (300 minor, +2 XP gained (base 5 halved/floored), no RUNE_XP). Then bot1 digs that very block
//     and re-places the same material at a different coordinate within 60s: the
//     self-break same-material offset must produce no new parent / LIFE_PAY / job XP.
// 6a. Explorer chunk: bot1 teleports into chunk (3126,3125) at x=50016 ->
//     explore_chunk (1500 minor, +10 XP gained (base 20 halved), RUNE_XP, life-xp +3) and a
//     life_first_discovery_chunks row for (bot1, world, 3126, 3125). Leaving and
//     re-entering the same chunk afterwards adds nothing (DUPLICATE path).
// 6b. Loot chest: RCON `setblock ... minecraft:chest` then always
//     `data merge block ... {LootTable:"minecraft:chests/simple_dungeon"}` (in that
//     order; no reliance on setblock NBT syntax), confirmed via blockDataText /
//     `data get block` containing simple_dungeon, bot1 opens it ->
//     explore_loot_chest (7000 minor, +45 XP gained (base 90 halved), RUNE_XP, life-xp +13 = floor(45*30/100)).
// 6c. Brush: RCON suspicious_sand, bot1 brushes it with a brush until the block
//     turns to sand -> explore_brush (3000 minor, +20 XP gained (base 40 halved), RUNE_XP,
//     life-xp +6). tryBrushUntilSand() looks at the block, sends ONE use packet
//     (activateBlock, falling back once to a raw block_place packet with the
//     shared monotonic sequence) and then waits silently: every extra use packet
//     would restart BrushItem's startUsingItem progress. The server finishes
//     brushing in ~5s (listener watch 200 ticks = 10s); one retry is allowed
//     within the 20s diagnostic timeout (block state / held / window / sends /
//     waitedMs / botPos / blockData).
// 7. Summary: every LIFE_PAY/LIFE_QUEST outbox row for bot1 is CONFIRMED with
//     treasury_minor=0, and no FuguLife/FuguCombat log errors (the harness-wide scan
//     in run.mjs additionally enforces fuguOrViaErrorCount=0, allowing only the
//     FuguProposalBridge DEVELOPMENT-secret warning).
//
// Generic reward checker notes (shared by all steps, following Slice 2B steps 8/9):
// - Expected gross/XP/rune are read from the parent's branch reservations (authoritative),
//   and the frozen canonical values above are asserted strictly when main_bps=10000 and
//   lv_start=1 (non-main Lv1; canonical XP/rune are the B-284 halved gained values
//   with rune = floor(gained*30/100), while canonical coin gross is unchanged).
//   A main-job (12000) parent therefore scales instead of failing.
// - QUEST_PROGRESS is asserted (claim present + quest progress increased) only when an
//   ACTIVE quest for that job exists at baseline, because the daily draw picks 3 of 7 jobs;
//   with none, that branch stays reserved-unfinished (Slice 2B step 9 precedent).
//   Baseline/verification quest lookups are bound to the player's latest day_key from
//   life_daily_quest_sets, so stale ACTIVE rows from previous days are never picked up.
// - RUNE_XP reservation rows are strict: withRune=true requires the row to exist
//   (even when reserved_rune_xp=0, e.g. bamboo) and never falls back to the canonical
//   value; withRune=false requires the row to be absent.
// - For the no-RUNE actions (crop/log/fish/place), players.yml life-xp is NOT asserted
//   unchanged: LifeRuneListener covers those actions separately (crop +10, log +6,
//   fish +25, place +2 life-xp; these listener grants are fixed amounts outside the
//   LifePayoutCalculator bps and are unchanged by B-284) precisely because the Life RUNE_XP branch is excluded.
//   The DB-side absence of a RUNE_XP reservation/claim is the strict check here; the
//   observed file delta is only noted. Bamboo/craft/livestock/explorer are not covered
//   by LifeRuneListener, so there the SPI life-xp gain is asserted; bamboo's zero gain
//   is only noted after a stable-read wait (a previous step's delayed listener grant
//   can land there), while its RUNE_XP reservation row (amount 0) remains a strict DB check.
// No file deletion or config writes here; the outer procedure / commander owns the
// full slot restore (life.db included; required between the two consecutive runs),
// the pre-existing plugins/FuguLife/config.yml, and replacing the overlay's
// placeholder explorer UUID with the fixed verification-world UUID before the run.

import { spawnSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";

// 14 min: join/arena prep, harvester digs (+optional livestock), up to 6 fishing casts
// (<=60s bite wait each), crafting, architect place+dig+replace, explorer teleports,
// loot chest, brush attempts, and per-action DB/rune waits must fit in the worst case.
export const budgetMs = 14 * 60 * 1000;

export const configSwaps = [
  { target: "plugins/FuguCore/config.yml", overlay: "overlays/b245b-life-slice3.yml" },
  { target: "plugins/FuguLife/config.yml", overlay: "overlays/b245b-life-slice3-fugulife.yml" },
];

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const ARENA_X = 50000;
const ARENA_Y = 151;
const ARENA_Z = 50000;
// Slice 3 props (all inside the forceloaded arena air space y=151..156 on floor y=150).
const CROP_FARMLAND = { x: 50002, y: 151, z: 50002 };
const CROP_WHEAT = { x: 50002, y: 152, z: 50002 };
const LOG_POS = { x: 50003, y: 151, z: 50002 };
const BAMBOO_DIRT = { x: 50004, y: 151, z: 50002 };
const BAMBOO_LOWER = { x: 50004, y: 152, z: 50002 };
const BAMBOO_DIG = { x: 50004, y: 153, z: 50002 };
const BAMBOO_TOP = { x: 50004, y: 154, z: 50002 };
const COW_SUMMON = { x: 50005.5, y: 151, z: 50002.5 };
const SHEEP_SUMMON = { x: 50007.5, y: 151, z: 50002.5 };
const BREED_COW_A = { x: 50005.0, y: 151, z: 50004.5 };
const BREED_COW_B = { x: 50005.8, y: 151, z: 50004.5 };
const CRAFT_TABLE = { x: 50008, y: 151, z: 50002 };
// (Fishing tank is built sealed in Step 3: stone perimeter walls x50005/50013 + z50004/50011,
// water x50006..50012/z50005..50010 y151..152, stand pillar at (50008,50007).)
// bot2 idle spot: dry arena floor at y=151 WEST of the pool (x<50006), never inside
// the water, so bot2 cannot drown when the pool is filled in step 3.
const BOT2_WAIT = { x: 49995.5, y: 151, z: 50005.5 };
const ARCH_POS_1 = { x: 50002, y: 151, z: 49998 };
const ARCH_FLOOR_1 = { x: 50002, y: 150, z: 49998 };
const ARCH_POS_2 = { x: 50003, y: 151, z: 49998 };
const ARCH_FLOOR_2 = { x: 50003, y: 150, z: 49998 };
// Explorer chunk: x=50016 is chunk 3126 (3126*16), z=50000 is chunk 3125. All pre-explorer
// steps keep bot1 at x<50016, so (3126,3125) is unvisited until step 6a.
const EXPLORE_DEST = { x: 50016.5, y: 151, z: 50000.5, chunkX: 3126, chunkZ: 3125 };
const LOOT_CHEST = { x: 50018, y: 151, z: 50000 };
const BRUSH_POS = { x: 50020, y: 151, z: 50002 };
const ARENA_FILL = { x0: 49990, z0: 49990, x1: 50031, z1: 50010 };
const TAG_COW = "b245bs3cow";
const TAG_SHEEP = "b245bs3sheep";
const TAG_BREED = "b245bs3breed";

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
    !(folder === "26.2" || /^slot-[1-9]\d*$/.test(folder) || /^b238-ephemeral(?:-[a-z0-9]+)+$/i.test(folder))
  ) {
    throw new Error(`refusing non-verify server path: ${serverHome}`);
  }
}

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
  const py = path.join(os.tmpdir(), `fugu-b245s3-sql-${process.pid}.py`);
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

export async function run(ctx) {
  const serverHome = process.env.FUGU_SERVER;
  assertVerify(serverHome);
  const lifeDb = path.join(serverHome, "plugins", "FuguLife", "life.db");
  const lifeConfig = path.join(serverHome, "plugins", "FuguLife", "config.yml");
  const combatPlayersYml = path.join(serverHome, "plugins", "FuguCombat", "players.yml");
  let bot1 = null;
  let bot2 = null;
  let placeSeq = 0;

  function lQuery(sql, params = []) {
    return sqlJson(lifeDb, sql, params);
  }

  function scalar(sql, params = []) {
    const row = lQuery(sql, params)[0];
    if (!row) return null;
    const value = row.c ?? Object.values(row)[0];
    return value === undefined || value === null ? null : Number(value);
  }

  async function waitUntil(label, fn, timeoutMs = 20_000, pollMs = 250) {
    const deadline = Date.now() + timeoutMs;
    let lastErr = "";
    while (Date.now() < deadline) {
      try {
        const result = await fn();
        if (result) return result;
      } catch (err) {
        lastErr = String(err);
      }
      await ctx.sleep(pollMs);
    }
    throw new Error(`timeout waiting for ${label}${lastErr ? `: ${lastErr}` : ""}`);
  }

  function fuguLifeLogErrors() {
    const scan = ctx.log.scanErrors();
    return scan.lines.filter((line) => /FuguLife|FuguCombat|dev\.fugu\.life/.test(line.text));
  }

  function assertNoFuguLogErrors(where) {
    const hits = fuguLifeLogErrors();
    if (hits.length > 0) {
      throw new Error(
        `${where} log errors: ${hits.slice(0, 3).map((h) => h.text).join(" || ").slice(0, 600)}`
      );
    }
  }

  function botUuid(name) {
    // Offline-mode UUID (Java UUID.nameUUIDFromBytes("OfflinePlayer:" + name), MD5 v3)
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

  const uuid1 = botUuid(BOT1);

  function vec3(bot, x, y, z) {
    const Position = bot.entity.position.constructor;
    return new Position(x, y, z);
  }

  // Server-side block confirmation via RCON `execute if block ...` (source of truth,
  // independent of the bot's client-side block cache).
  async function serverBlockIs(pos, material, windowMs = 1_200, pollMs = 200) {
    const deadline = Date.now() + windowMs;
    let lastReply = "";
    while (Date.now() <= deadline) {
      lastReply = strip(
        await ctx.rcon.command(
          `execute in minecraft:overworld if block ${pos.x} ${pos.y} ${pos.z} minecraft:${material}`
        )
      );
      if (/Test passed|passed/i.test(lastReply)) return true;
      if (Date.now() + pollMs > deadline) break;
      await ctx.sleep(pollMs);
    }
    return false;
  }

  async function blockDataText(pos) {
    return strip(await ctx.rcon.command(`data get block ${pos.x} ${pos.y} ${pos.z}`));
  }

  // ---- window helpers (Slice 2B container helpers, reused) ----

  function lifeXpValues() {
    if (!fs.existsSync(combatPlayersYml)) return [];
    const yml = fs.readFileSync(combatPlayersYml, "utf8");
    return [...yml.matchAll(/life-xp:\s*(\d+)/g)].map((m) => Number(m[1]));
  }

  function countInv(name) {
    return bot1.inventory
      .items()
      .filter((it) => it.name === name)
      .reduce((sum, it) => sum + it.count, 0);
  }

  function invDump() {
    return bot1.inventory
      .items()
      .map((it) => `${it.name}x${it.count}`)
      .join(",");
  }

  function itemSig(item) {
    if (!item) return "empty";
    let extra = "";
    try {
      extra = JSON.stringify(item.components ?? item.nbt ?? "");
    } catch {
      extra = "";
    }
    return `${item.name}|${item.count}|${extra}`;
  }

  function winSlots() {
    return bot1.currentWindow ? bot1.currentWindow.slots : [];
  }

  function slotDump(from = 0) {
    return winSlots()
      .map((it, i) => (i >= from && it ? `${i}:${it.name}x${it.count}` : null))
      .filter(Boolean)
      .join(",");
  }

  function closeBotWindow() {
    try {
      if (bot1 && bot1.currentWindow) bot1.closeWindow(bot1.currentWindow);
    } catch {
      // ignore close failures; quit in finally is the backstop
    }
  }

  function cursorStack() {
    const win = bot1.currentWindow;
    if (!win) return null;
    const cursor = win.selectedItem ?? win.cursorItem ?? win.clickedItem;
    return cursor && cursor.name && Number(cursor.count) > 0 ? cursor : null;
  }

  function assertCursorEmpty(label) {
    const cursor = cursorStack();
    if (cursor) {
      throw new Error(`${label}: cursor still holds ${cursor.name}x${cursor.count} after placement`);
    }
  }

  // Opens the container at blockPos with activateBlock (windowOpen race like b248).
  // Window size is logged/checked loosely: raw slots are topSize container slots followed
  // by the 36 player slots (crafting grid topSize=10, chest topSize=27 on this stack).
  // recreateBlock (optional) replaces the plain setblock retry so a loot chest keeps its
  // LootTable NBT instead of being overwritten with a plain chest.
  async function openContainerWindow({ blockPos, standPos, expectedNames, topSize, label, recreateBlock = null }) {
    await ctx.rcon.command(`tp ${BOT1} ${standPos.x} ${standPos.y} ${standPos.z} 0 0`);
    await ctx.sleep(500);
    let block = null;
    for (let attempt = 1; attempt <= 3 && !block; attempt++) {
      try {
        block = await waitUntil(
          `${label} block at ${blockPos.x},${blockPos.y},${blockPos.z}`,
          () => {
            const b = bot1.blockAt(vec3(bot1, blockPos.x, blockPos.y, blockPos.z));
            return b && expectedNames.includes(b.name) ? b : null;
          },
          4_000,
          150
        );
      } catch {
        block = null;
      }
      if (!block) {
        if (recreateBlock) {
          await recreateBlock();
        } else {
          await ctx.rcon.command(
            `execute in minecraft:overworld run setblock ${blockPos.x} ${blockPos.y} ${blockPos.z} minecraft:${expectedNames[0]}`
          );
        }
        await ctx.sleep(400);
      }
    }
    if (!block) {
      throw new Error(`${label} block missing at ${blockPos.x},${blockPos.y},${blockPos.z} after setblock retries`);
    }
    let win = null;
    for (let attempt = 1; attempt <= 3 && !win; attempt++) {
      if (bot1.currentWindow) {
        closeBotWindow();
        await ctx.sleep(300);
      }
      await bot1.lookAt(vec3(bot1, blockPos.x + 0.5, blockPos.y + 0.5, blockPos.z + 0.5), true);
      const openedWinP = new Promise((resolve, reject) => {
        const timer = setTimeout(() => {
          bot1.removeListener("windowOpen", onOpen);
          reject(new Error(`${label} window did not open (windowOpen timeout)`));
        }, 3_500);
        function onOpen(opened) {
          clearTimeout(timer);
          bot1.removeListener("windowOpen", onOpen);
          resolve(opened);
        }
        bot1.on("windowOpen", onOpen);
      });
      openedWinP.catch(() => {});
      try {
        await bot1.activateBlock(block);
        win = await openedWinP;
      } catch {
        win = null;
      }
      if (win && win.slots.length < topSize) {
        ctx.note(`${label} attempt ${attempt}: undersized window type=${win.type} slots=${win.slots.length}`);
        closeBotWindow();
        win = null;
      }
      if (!win) await ctx.sleep(300);
    }
    if (!win) {
      throw new Error(
        `${label} window did not open at ${blockPos.x},${blockPos.y},${blockPos.z} ` +
          `(block=${block.name} botPos=${bot1.entity.position} curWin=${bot1.currentWindow ? bot1.currentWindow.type : "none"})`
      );
    }
    ctx.note(`${label} window open type=${win.type} slots=${win.slots.length} topSize=${topSize}`);
    return win;
  }

  function findPlayerSlot(matches, topSize) {
    const slots = winSlots();
    for (let i = topSize; i < slots.length; i++) {
      if (slots[i] && matches(slots[i])) return i;
    }
    return -1;
  }

  // ---- generic Slice 3 reward verification (Slice 2B steps 8/9 pattern) ----

  function jobXpNow(jobId) {
    return scalar("SELECT total_xp AS c FROM life_job_progress WHERE player_uuid=? AND job_id=?", [uuid1, jobId]);
  }

  function actionParentCount(actionKey, jobId) {
    return scalar(
      "SELECT COUNT(*) AS c FROM life_activity_parents WHERE player_uuid=? AND action_key=? AND job_id=?",
      [uuid1, actionKey, jobId]
    );
  }

  function lifePayCount() {
    return scalar(
      "SELECT COUNT(*) AS c FROM life_payout_outbox WHERE player_uuid=? AND payout_kind='LIFE_PAY'",
      [uuid1]
    );
  }

  // Latest (today's) quest-set day_key for bot1, used to bind every
  // life_daily_quests lookup so stale ACTIVE rows from previous days are ignored.
  function latestQuestDayKey() {
    const row = lQuery(
      "SELECT day_key FROM life_daily_quest_sets WHERE player_uuid=? ORDER BY day_key DESC LIMIT 1",
      [uuid1]
    )[0];
    return row && row.day_key != null ? String(row.day_key) : null;
  }

  function captureBaseline(actionKey, jobId) {
    const jobXp = jobXpNow(jobId);
    if (jobXp === null) throw new Error(`job ${jobId} progress missing at baseline for ${actionKey}`);
    const parents = lQuery(
      "SELECT canonical_parent_id FROM life_activity_parents WHERE player_uuid=? AND action_key=?",
      [uuid1, actionKey]
    );
    const pays = lQuery(
      "SELECT business_id FROM life_payout_outbox WHERE player_uuid=? AND payout_kind='LIFE_PAY'",
      [uuid1]
    );
    const questDayKey = latestQuestDayKey();
    const quests = questDayKey
      ? lQuery(
          "SELECT day_key, slot, template_id, goal, progress, status FROM life_daily_quests " +
            "WHERE player_uuid=? AND day_key=? AND job_id=? AND status=0 ORDER BY slot",
          [uuid1, questDayKey, jobId]
        )
      : [];
    return {
      parentIds: new Set(parents.map((r) => r.canonical_parent_id)),
      lifePayIds: new Set(pays.map((r) => r.business_id)),
      jobXp,
      questDayKey,
      quest: quests.length > 0 ? quests[0] : null,
      lifeXpValues: lifeXpValues(),
    };
  }

  async function waitForNewParent(baseline, actionKey, jobId, timeoutMs) {
    try {
      await waitUntil(
        `new ${actionKey} parent`,
        () => {
          const rows = lQuery(
            "SELECT canonical_parent_id FROM life_activity_parents WHERE player_uuid=? AND action_key=? AND job_id=?",
            [uuid1, actionKey, jobId]
          ).filter((r) => !baseline.parentIds.has(r.canonical_parent_id));
          return rows.length >= 1 ? rows : null;
        },
        timeoutMs,
        250
      );
      return true;
    } catch {
      return false;
    }
  }

  function formatVerified(prefix, v) {
    const questPart = v.questNow
      ? ` quest day=${v.questNow.day_key ?? "?"} slot=${v.questNow.slot} progress=${v.questNow.progress}/${v.questNow.goal} status=${v.questNow.status}`
      : ` questBaseline=none (QUEST_PROGRESS claim not required)`;
    return (
      `${prefix}: parent=${v.parent.canonical_parent_id.slice(0, 12)} op=${v.parent.operation_id} ` +
      `job=${v.parent.job_id} action=${v.parent.action_key} count=${v.parent.count} ` +
      `main_bps=${v.parent.main_bps} lv=${v.parent.lv_start} canonical=${v.canonicalApplied} claims=${v.claims.join(",")}, ` +
      `LIFE_PAY ${v.row.business_id} CONFIRMED gross=${v.row.gross_minor} net=${v.row.net_minor} treasury=0, ` +
      `jobXp=${v.jobXpNow} (+${v.expectedXp}) runeReserved=${v.expectedRune}${questPart}`
    );
  }

  // Waits for the new parent of actionKey/jobId, then strictly checks reservations,
  // branch claims, the LIFE_PAY outbox row (source_event_id join, Slice 2B style),
  // cumulative job XP and (when an ACTIVE quest existed at baseline) quest progress.
  async function verifyActionReward({
    label,
    actionKey,
    jobId,
    canonicalGross,
    canonicalXp,
    canonicalRune,
    withRune,
    count = 1,
    baseline,
    timeoutMs = 30_000,
  }) {
    return await waitUntil(
      `${label} activity rewards`,
      () => {
        const parents = lQuery(
          "SELECT canonical_parent_id, operation_id, job_id, action_key, count, main_bps, lv_start " +
            "FROM life_activity_parents WHERE player_uuid=? AND action_key=? AND job_id=?",
          [uuid1, actionKey, jobId]
        ).filter((r) => !baseline.parentIds.has(r.canonical_parent_id));
        if (parents.length !== 1) throw new Error(`new ${actionKey} parents=${parents.length} expected=1`);
        const parent = parents[0];
        if (Number(parent.count) !== count) {
          throw new Error(`${actionKey} parent count=${parent.count} expected=${count}`);
        }
        const reservations = Object.fromEntries(
          lQuery(
            "SELECT reward_branch, reserved_payout_minor, reserved_gained_xp, reserved_rune_xp " +
              "FROM life_activity_branch_reservations WHERE canonical_parent_id=?",
            [parent.canonical_parent_id]
          ).map((r) => [r.reward_branch, r])
        );
        const expectedGross = reservations.COIN_PAYOUT
          ? Number(reservations.COIN_PAYOUT.reserved_payout_minor)
          : canonicalGross * count;
        const expectedXp = reservations.JOB_XP
          ? Number(reservations.JOB_XP.reserved_gained_xp)
          : canonicalXp * count;
        if (!withRune && reservations.RUNE_XP) {
          throw new Error(`${actionKey} must have no RUNE_XP reservation but found reserved_rune_xp=${reservations.RUNE_XP.reserved_rune_xp}`);
        }
        if (withRune && !reservations.RUNE_XP) {
          // Strict: the RUNE_XP reservation ROW must exist even when the reserved
          // amount is 0 (bamboo). Never fall back to canonicalRune here.
          throw new Error(
            `${actionKey} must have a RUNE_XP reservation row in life_activity_branch_reservations ` +
              `(parent=${parent.canonical_parent_id.slice(0, 12)}) but none was found`
          );
        }
        const expectedRune = withRune ? Number(reservations.RUNE_XP.reserved_rune_xp) : 0;
        const canonicalApplied = Number(parent.main_bps) === 10000 && Number(parent.lv_start) === 1;
        if (canonicalApplied) {
          if (expectedGross !== canonicalGross * count || expectedXp !== canonicalXp * count || expectedRune !== canonicalRune) {
            throw new Error(
              `non-main Lv1 ${actionKey} reservations gross=${expectedGross} xp=${expectedXp} rune=${expectedRune} ` +
                `expected ${canonicalGross * count}/${canonicalXp * count}/${canonicalRune}`
            );
          }
        } else if (expectedGross <= 0 || expectedXp <= 0) {
          throw new Error(`${actionKey} reservations gross=${expectedGross} xp=${expectedXp} must be >0 (main_bps=${parent.main_bps} lv=${parent.lv_start})`);
        }
        const claims = lQuery(
          "SELECT reward_branch FROM life_activity_branch_claims WHERE canonical_parent_id=?",
          [parent.canonical_parent_id]
        ).map((r) => r.reward_branch);
        for (const branch of ["COIN_PAYOUT", "JOB_XP"]) {
          if (!claims.includes(branch)) throw new Error(`${actionKey} claims=${claims.join(",")} missing ${branch}`);
        }
        if (withRune && !claims.includes("RUNE_XP")) {
          throw new Error(`${actionKey} claims=${claims.join(",")} missing RUNE_XP`);
        }
        if (!withRune && claims.includes("RUNE_XP")) {
          throw new Error(`${actionKey} claims=${claims.join(",")} must not contain RUNE_XP`);
        }
        if (baseline.quest && !claims.includes("QUEST_PROGRESS")) {
          throw new Error(`${actionKey} claims=${claims.join(",")} missing QUEST_PROGRESS (ACTIVE quest slot=${baseline.quest.slot} at baseline)`);
        }
        let outbox = lQuery(
          "SELECT business_id, payout_kind, status, gross_minor, net_minor, tax_delta_minor, " +
            "treasury_minor, burn_minor, source_event_id FROM life_payout_outbox " +
            "WHERE player_uuid=? AND payout_kind='LIFE_PAY' AND source_event_id=?",
          [uuid1, `${parent.canonical_parent_id}:COIN_PAYOUT`]
        );
        if (outbox.length === 0) {
          outbox = lQuery(
            "SELECT business_id, payout_kind, status, gross_minor, net_minor, tax_delta_minor, " +
              "treasury_minor, burn_minor, source_event_id FROM life_payout_outbox " +
              "WHERE player_uuid=? AND payout_kind='LIFE_PAY'",
            [uuid1]
          ).filter((r) => !baseline.lifePayIds.has(r.business_id) && Number(r.gross_minor) === expectedGross);
        }
        if (outbox.length !== 1) throw new Error(`${actionKey} LIFE_PAY rows=${outbox.length} expected=1`);
        const row = outbox[0];
        if (row.status !== "CONFIRMED") throw new Error(`${actionKey} outbox status=${row.status}`);
        if (
          Number(row.gross_minor) !== expectedGross ||
          Number(row.net_minor) !== expectedGross ||
          Number(row.treasury_minor) !== 0 ||
          Number(row.burn_minor) !== 0
        ) {
          throw new Error(
            `${actionKey} outbox gross=${row.gross_minor} net=${row.net_minor} expected=${expectedGross} ` +
              `treasury=${row.treasury_minor} burn=${row.burn_minor}`
          );
        }
        const jobXp = jobXpNow(jobId);
        if (jobXp !== baseline.jobXp + expectedXp) {
          throw new Error(`${actionKey} job${jobId} total_xp=${jobXp} expected=${baseline.jobXp}+${expectedXp}`);
        }
        let questNow = null;
        if (baseline.quest) {
          const questDayKey = baseline.questDayKey || baseline.quest.day_key || null;
          if (!questDayKey) {
            throw new Error(`${actionKey} baseline quest slot=${baseline.quest.slot} has no day_key to bind`);
          }
          questNow = lQuery(
            "SELECT day_key, slot, progress, status, goal FROM life_daily_quests " +
              "WHERE player_uuid=? AND day_key=? AND slot=?",
            [uuid1, questDayKey, baseline.quest.slot]
          )[0];
          if (!questNow) throw new Error(`${actionKey} quest slot=${baseline.quest.slot} disappeared`);
          const prog = Number(questNow.progress);
          const baseProg = Number(baseline.quest.progress);
          const goal = Number(questNow.goal);
          if (!(prog > baseProg && prog <= goal)) {
            throw new Error(`${actionKey} quest progress=${prog} expected >${baseProg} and <=goal=${goal} (status=${questNow.status})`);
          }
        }
        return { parent, claims, row, expectedGross, expectedXp, expectedRune, jobXpNow: jobXp, questNow, canonicalApplied };
      },
      timeoutMs,
      500
    );
  }

  // FuguCombat players.yml life-xp gain via the Life RUNE_XP branch (reserved rune XP).
  // Per-index gain is accepted (bot1 is the gaining entry) as well as the Slice 2B
  // max-baseline form, so entry ordering in the file cannot flake the check.
  async function waitLifeXpGain(label, baselineValues, expectedRune, timeoutMs = 27_000) {
    if (expectedRune <= 0) {
      ctx.note(`${label}: expected rune=${expectedRune}; no life-xp gain wait`);
      return 0;
    }
    return await waitUntil(
      `${label} rune life-xp`,
      () => {
        const values = lifeXpValues();
        if (values.length === 0) throw new Error("FuguCombat players.yml has no life-xp entries yet");
        let perIndexGain = -Infinity;
        for (let i = 0; i < values.length; i++) {
          const base = i < baselineValues.length ? baselineValues[i] : 0;
          perIndexGain = Math.max(perIndexGain, values[i] - base);
        }
        const maxBaseline = baselineValues.length ? Math.max(0, ...baselineValues) : 0;
        if (perIndexGain >= expectedRune || values.some((v) => v >= maxBaseline + expectedRune)) {
          return perIndexGain;
        }
        throw new Error(
          `life-xp values=${values.join(",")} baseline=[${baselineValues.join(",")}] expected gain>=${expectedRune} (perIndexGain=${perIndexGain})`
        );
      },
      timeoutMs,
      500
    );
  }

  // Relaxed by design (Patrol D): LifeRuneListener grants async life-xp for
  // crop/log/fish/place actions, and a grant from the PREVIOUS step can land
  // late during this check, so an exact array-equality FAIL would be flaky.
  // Wait until two reads 300ms apart agree (max 2s), then NOTE the delta
  // instead of failing. The strict DB-side check stays in verifyActionReward:
  // RUNE_XP reservation presence/absence per action is still enforced there.
  async function assertLifeXpUnchanged(label, baselineValues) {
    const deadline = Date.now() + 2_000;
    let prevKey = null;
    let stable = null;
    while (Date.now() < deadline) {
      const cur = lifeXpValues();
      const key = cur.join(",");
      if (prevKey !== null && key === prevKey) {
        stable = cur;
        break;
      }
      prevKey = key;
      await ctx.sleep(300);
    }
    const after = stable ?? lifeXpValues();
    const before = baselineValues;
    const same = after.length === before.length && after.every((v, i) => v === before[i]);
    ctx.note(
      `${label}: life-xp stable read unchanged=${same} before=[${before.join(",")}] after=[${after.join(",")}] ` +
        `(note only: async LifeRuneListener / previous-step delayed grants may land here; ` +
        `DB RUNE_XP reservation checks remain strict and are enforced in verifyActionReward)`
    );
    return after;
  }

  // Notes the players.yml delta for LifeRuneListener-covered actions (crop/log/fish/place).
  // Deliberately not asserted: the listener grants its own life-xp for those actions.
  async function noteListenerLifeXpDelta(label, baselineValues) {
    await ctx.sleep(800);
    const after = lifeXpValues();
    let delta = 0;
    for (let i = 0; i < after.length; i++) {
      const base = i < baselineValues.length ? baselineValues[i] : 0;
      delta = Math.max(delta, after[i] - base);
    }
    ctx.note(
      `${label}: players.yml life-xp max per-entry delta=+${delta} after=[${after.join(",")}] ` +
        `(LifeRuneListener separate grant for this action; Life RUNE_XP branch absence is verified in life.db)`
    );
    return delta;
  }

  // ---- bot action helpers ----

  async function tpBot(x, y, z, yaw = 0, pitch = 0) {
    await ctx.rcon.command(`tp ${BOT1} ${x} ${y} ${z} ${yaw} ${pitch}`);
    await ctx.sleep(500);
  }

  // /tp raises PlayerTeleportEvent only, so PlayerMoveEvent listeners never fire.
  // A short forward nudge after a teleport makes the server see an actual move.
  async function nudgeMove(ms = 400) {
    try {
      bot1.setControlState("forward", true);
      await ctx.sleep(ms);
    } finally {
      bot1.setControlState("forward", false);
    }
  }

  async function giveAndWait(name, count = 1) {
    const before = countInv(name);
    await ctx.rcon.command(`give ${BOT1} minecraft:${name} ${count}`);
    await waitUntil(
      `${name} x${count} in inventory`,
      () => countInv(name) >= before + count,
      8_000,
      200
    );
  }

  async function equipByName(name, { requireHeld = false } = {}) {
    const item = bot1.inventory.items().find((it) => it.name === name);
    if (!item) throw new Error(`equipByName: ${name} not in inventory [${invDump()}]`);
    if (bot1.heldItem && bot1.heldItem.name === name) return item;
    try {
      await bot1.equip(item, "hand");
    } catch (err) {
      ctx.note(`equip ${name} failed: ${err.message}`);
    }
    await ctx.sleep(300);
    const held = bot1.heldItem ? bot1.heldItem.name : "none";
    if (held !== name) {
      ctx.note(`equip ${name}: held=${held} after equip attempt (inv=[${invDump()}])`);
      if (requireHeld) throw new Error(`equip ${name} failed: held=${held}`);
    }
    return item;
  }

  function findEntities(name, maxDist = 12) {
    const bot = bot1;
    const out = [];
    const bp = bot.entity.position;
    for (const e of Object.values(bot.entities || {})) {
      if (!e || e.name !== name) continue;
      if (bp.distanceTo(e.position) <= maxDist) out.push(e);
    }
    return out.sort((a, b) => bp.distanceTo(a.position) - bp.distanceTo(b.position));
  }

  async function killTagged(tag) {
    try {
      const reply = strip(await ctx.rcon.command(`kill @e[tag=${tag}]`));
      ctx.note(`kill @e[tag=${tag}]: ${reply.slice(0, 120)}`);
    } catch (err) {
      ctx.note(`kill @e[tag=${tag}] failed: ${err.message}`);
    }
  }

  // Digs the block at pos with bot1 (real dig) and confirms air server-side.
  // resetBlock (optional) recreates the exact prop between attempts.
  async function digBlockAndConfirmAir({ pos, expectedNames, label, resetBlock = null }) {
    let serverAir = false;
    for (let attempt = 1; attempt <= 3 && !serverAir; attempt++) {
      const block = await waitUntil(
        `${label} block at ${pos.x},${pos.y},${pos.z} (attempt ${attempt})`,
        () => {
          const b = bot1.blockAt(vec3(bot1, pos.x, pos.y, pos.z));
          return b && expectedNames.includes(b.name) ? b : null;
        },
        5_000,
        100
      );
      await bot1.lookAt(block.position.offset(0.5, 0.5, 0.5), true);
      try {
        await Promise.race([
          bot1.dig(block, true),
          new Promise((_, reject) => setTimeout(() => reject(new Error(`dig timeout ${label} attempt ${attempt}`)), 15_000)),
        ]);
      } catch (err) {
        ctx.note(`dig ${label} attempt ${attempt} failed: ${err.message}`);
      }
      serverAir = await serverBlockIs(pos, "air", 1_500);
      ctx.note(`dig ${label} attempt ${attempt}: serverAir=${serverAir} held=${bot1.heldItem ? bot1.heldItem.name : "none"}`);
      if (!serverAir && attempt < 3 && resetBlock) {
        await resetBlock();
        await ctx.sleep(350);
      }
    }
    if (!serverAir) throw new Error(`server did not break ${label} block at ${pos.x},${pos.y},${pos.z}`);
  }

  // Player-places material onto floorPos (BlockPlaceEvent route), Slice 2B step 6 style:
  // placeBlock first, raw block_place packet fallback, server-side confirmation.
  async function placePlayerBlock({ targetPos, floorPos, floorName, material, label }) {
    let placed = false;
    for (let attempt = 1; attempt <= 3 && !placed; attempt++) {
      await ctx.rcon.command(
        `execute in minecraft:overworld run setblock ${targetPos.x} ${targetPos.y} ${targetPos.z} minecraft:air`
      );
      await ctx.sleep(200);
      await equipByName(material);
      await ctx.sleep(250);
      const floorBlock = bot1.blockAt(vec3(bot1, floorPos.x, floorPos.y, floorPos.z));
      if (!floorBlock || (floorName && floorBlock.name !== floorName)) {
        ctx.note(
          `${label} attempt ${attempt}: floor block at ${floorPos.x},${floorPos.y},${floorPos.z} is ${
            floorBlock ? floorBlock.name : "null"
          } expected=${floorName || "?"} (arena broken)`
        );
        await ctx.sleep(400);
        continue;
      }
      await bot1.lookAt(vec3(bot1, targetPos.x + 0.5, targetPos.y + 0.5, targetPos.z + 0.5), true);
      try {
        await bot1.placeBlock(floorBlock, vec3(bot1, 0, 1, 0));
      } catch (err) {
        ctx.note(`${label} placeBlock attempt ${attempt} failed: ${String(err && err.message ? err.message : err).slice(0, 160)}`);
      }
      placed = await serverBlockIs(targetPos, material, 1_200);
      if (!placed) {
        try {
          placeSeq += 1;
          bot1._client.write("block_place", {
            hand: "main_hand",
            location: floorBlock.position,
            direction: 1,
            cursorX: 0.5,
            cursorY: 1.0,
            cursorZ: 0.5,
            insideBlock: false,
            worldBorderHit: false,
            sequence: placeSeq,
          });
          ctx.note(`raw block_place fallback ${label} attempt ${attempt} seq=${placeSeq}`);
        } catch (err) {
          ctx.note(`raw block_place ${label} attempt ${attempt} failed: ${err.message}`);
        }
        placed = await serverBlockIs(targetPos, material, 1_500);
      }
      ctx.note(`${label} attempt ${attempt}: serverPlaced=${placed} at ${targetPos.x},${targetPos.y},${targetPos.z}`);
      if (!placed) await ctx.sleep(300);
    }
    return placed;
  }

  // Real fishing: cast (activateItem) -> bobber settles -> bite (y-drop / velocity) ->
  // reel (activateItem) -> inventory must actually grow (b248-proven confirmation
  // style: bite detection alone never counts as a catch). Adapted from the proven
  // b248 fishOneCatch helper; aim points are tried in order and a cast landing
  // outside water, a no-bite cast, or a reel with no inventory increase is
  // retried with the next aim (max 6 casts, each within 60s). Aims target the
  // water surface (y=153) east of the stand pillar column at (50008, 50007):
  // bot1 stands on the pillar top (feet y=153), so the bobber must settle in
  // the water blocks at y=152 east of the pillar, never on the pillar itself.
  function invTotalsByName() {
    const totals = {};
    for (const it of bot1.inventory.items()) {
      totals[it.name] = (totals[it.name] || 0) + Number(it.count || 0);
    }
    return totals;
  }

  function invTotalCount(totals) {
    return Object.values(totals).reduce((sum, n) => sum + n, 0);
  }

  function invGainedName(before, after) {
    for (const [name, n] of Object.entries(after)) {
      if (n > (before[name] || 0)) return name;
    }
    return null;
  }

  async function fishOneCatch() {
    await giveAndWait("fishing_rod", 1);
    await equipByName("fishing_rod", { requireHeld: true });
    try {
      await ctx.rcon.command(`enchant ${BOT1} minecraft:lure 3`);
    } catch (err) {
      ctx.note(`lure enchant failed (non-fatal): ${err.message}`);
    }
    await ctx.sleep(300);
    const aims = [
      { x: 50009.5, y: 153.0, z: 50007.5 },
      { x: 50010.5, y: 153.0, z: 50007.5 },
      { x: 50009.5, y: 153.0, z: 50008.5 },
      { x: 50010.5, y: 153.0, z: 50008.5 },
      { x: 50011.5, y: 153.0, z: 50007.5 },
      { x: 50010.5, y: 153.0, z: 50006.5 },
    ];
    for (let cast = 0; cast < aims.length; cast++) {
      const aim = aims[cast];
      let bobber = null;
      let settledY = null;
      let settled = false;
      let biteTrigger = null;
      const client = bot1._client || null;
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
          setBite("entity_velocity", `velY=${velY} dy=${bobber.position ? (bobber.position.y - settledY).toFixed(3) : "n/a"}`);
        }
      };
      if (client && typeof client.on === "function") client.on("entity_velocity", onEntityVelocity);
      try {
        await bot1.lookAt(vec3(bot1, aim.x, aim.y, aim.z), true);
        await ctx.sleep(200);
        const invBeforeCast = invTotalsByName();
        const castStartedAt = Date.now();
        bot1.activateItem(); // cast
        const appearDeadline = Date.now() + 3_000;
        while (Date.now() < appearDeadline && !bobber) {
          bobber = findEntities("fishing_bobber", 24)[0] || null;
          if (!bobber) await ctx.sleep(100);
        }
        ctx.note(
          `fish cast=${cast + 1} bobber=${bobber ? bobber.id : "none"}` +
            (bobber && bobber.position
              ? ` pos=${bobber.position.x.toFixed(1)},${bobber.position.y.toFixed(1)},${bobber.position.z.toFixed(1)} aim=${aim.x},${aim.y},${aim.z}`
              : ` aim=${aim.x},${aim.y},${aim.z}`)
        );
        if (!bobber) continue;
        await ctx.sleep(2_000);
        bobber = bot1.entities[bobber.id] || bobber;
        if (!bobber || !bobber.position) {
          ctx.note(`fish cast=${cast + 1} bobber lost before settled`);
          continue;
        }
        const bobberBlock = bot1.blockAt(bobber.position);
        const bobberBlockName = bobberBlock ? bobberBlock.name : "null";
        if (bobberBlockName !== "water") {
          ctx.note(
            `fish cast=${cast + 1} bobber not in water (block=${bobberBlockName} pos=${bobber.position}) - reel and retry next aim`
          );
          bot1.activateItem();
          await ctx.sleep(600);
          continue;
        }
        settledY = bobber.position.y;
        settled = true;
        ctx.note(
          `fish cast=${cast + 1} settledY=${settledY.toFixed(3)} settledPos=${bobber.position.x.toFixed(3)},${bobber.position.y.toFixed(3)},${bobber.position.z.toFixed(3)}`
        );
        const castDeadline = castStartedAt + 60_000;
        let minDy = 0;
        while (Date.now() < castDeadline && !biteTrigger) {
          const cur = bot1.entities[bobber.id];
          if (!cur || !cur.position) break;
          bobber = cur;
          const dy = bobber.position.y - settledY;
          if (dy < minDy) minDy = dy;
          if (bobber.position.y <= settledY - 0.2) {
            setBite("y-drop", `dy=${dy.toFixed(3)}`);
            break;
          }
          await ctx.sleep(50);
        }
        if (!biteTrigger) {
          ctx.note(`fish cast=${cast + 1} no bite within 60s settledY=${settledY.toFixed(3)} minDy=${minDy.toFixed(3)}`);
          if (bot1.entities[bobber.id]) {
            bot1.activateItem();
            await ctx.sleep(600);
          }
          continue;
        }
        bot1.activateItem(); // reel in
        await ctx.sleep(1_200);
        // Bite != catch: only an actual inventory increase (any vanilla catch:
        // fish / treasure / junk) counts as success, as in b248. Poll briefly
        // for the delivered item; otherwise re-cast with the next aim.
        let caughtName = null;
        try {
          await waitUntil(
            `fish cast=${cast + 1} catch in inventory`,
            () => {
              const after = invTotalsByName();
              if (invTotalCount(after) <= invTotalCount(invBeforeCast)) {
                throw new Error(
                  `invTotal=${invTotalCount(after)} beforeCast=${invTotalCount(invBeforeCast)} inv=[${invDump()}]`
                );
              }
              caughtName = invGainedName(invBeforeCast, after);
              return caughtName;
            },
            4_000,
            200
          );
        } catch (err) {
          ctx.note(
            `fish cast=${cast + 1} bite=${biteTrigger} reeled=true but NO inventory increase ` +
              `(${String(err && err.message ? err.message : err).slice(0, 200)}); re-cast`
          );
          continue;
        }
        ctx.note(
          `fish cast=${cast + 1} bite=${biteTrigger} settledY=${settledY.toFixed(3)} reeled=true ` +
            `caught=${caughtName} inv=[${invDump()}]`
        );
        return { cast: cast + 1, biteTrigger, caught: caughtName };
      } finally {
        if (client && typeof client.removeListener === "function") {
          client.removeListener("entity_velocity", onEntityVelocity);
        }
      }
    }
    throw new Error(
      `fishing catch not observed after ${aims.length} casts (60s bite wait each; ` +
        `no reel produced an inventory increase) ` +
        `(botPos=${bot1.entity.position} held=${bot1.heldItem ? bot1.heldItem.name : "none"} inv=[${invDump()}])`
    );
  }

  // Crafts one wooden_pickaxe on the real crafting table. Primary route: manual window
  // clicks (pick up stacks, right-click single placement into the shaped grid, shift-click
  // the result out). Fallback: bot.craft via recipesFor, as proven in craft-affix.
  async function craftWoodenPickaxeOnce(baseCount) {
    const topSize = 10;
    const manualAttempt = async () => {
      const win = await openContainerWindow({
        blockPos: CRAFT_TABLE,
        standPos: { x: 50007.5, y: 151, z: 50002.5 },
        expectedNames: ["crafting_table"],
        topSize,
        label: "crafting table",
      });
      if (win.slots.length !== 46) {
        throw new Error(`unexpected crafting window slots=${win.slots.length} type=${win.type} (expected 46)`);
      }
      const pickUp = async (itemName) => {
        const idx = findPlayerSlot((it) => it.name === itemName, topSize);
        if (idx < 0) throw new Error(`craft: ${itemName} not found in player slots [${slotDump(topSize)}]`);
        await bot1.clickWindow(idx, 0, 0);
        await ctx.sleep(200);
        const cur = cursorStack();
        if (!cur || cur.name !== itemName) {
          throw new Error(`craft: picking up ${itemName} from slot ${idx} left cursor=${itemSig(cur)} window=[${slotDump(0)}]`);
        }
        return cur;
      };
      const rightPlaceOne = async (gridSlot) => {
        await bot1.clickWindow(gridSlot, 1, 0);
        await ctx.sleep(200);
      };
      const returnCursor = async () => {
        if (!cursorStack()) return;
        const emptyIdx = winSlots().findIndex((it, i) => i >= topSize && !it);
        if (emptyIdx < 0) throw new Error(`craft: no empty player slot to return cursor stack [${slotDump(0)}]`);
        await bot1.clickWindow(emptyIdx, 0, 0);
        await ctx.sleep(200);
      };
      ctx.note(`craft window=${win.type} slots=${win.slots.length} player=[${slotDump(topSize)}]`);
      // Shaped wooden_pickaxe on the 3x3 crafting-table grid (window slot 0=result,
      // slots 1-9 row-major: 1 2 3 / 4 5 6 / 7 8 9): planks across the TOP row
      // (1,2,3), sticks in the centre column (5,8). Right-click places one item
      // from the cursor stack per click.
      await pickUp("oak_planks");
      await rightPlaceOne(1);
      await rightPlaceOne(2);
      await rightPlaceOne(3);
      await returnCursor();
      await pickUp("stick");
      await rightPlaceOne(5);
      await rightPlaceOne(8);
      await returnCursor();
      assertCursorEmpty("craft grid placement");
      await waitUntil(
        "wooden_pickaxe in crafting result slot",
        () => {
          const it = winSlots()[0];
          return it && it.name === "wooden_pickaxe" ? it : null;
        },
        3_000,
        150
      ).catch((err) => {
        throw new Error(`${err.message}; grid/result window=[${slotDump(0)}] inv=[${invDump()}]`);
      });
      ctx.note(`craft result slot0=${itemSig(winSlots()[0])} window=[${slotDump(0)}]`);
      await bot1.clickWindow(0, 0, 1); // shift-click take-out (CraftItemEvent route)
      await ctx.sleep(400);
      closeBotWindow();
      await ctx.sleep(400);
      await waitUntil(
        "wooden_pickaxe delivered to inventory",
        () => {
          const n = countInv("wooden_pickaxe");
          if (n < baseCount + 1) throw new Error(`wooden_pickaxe count=${n} expected>=${baseCount + 1} inv=[${invDump()}]`);
          return true;
        },
        4_000,
        200
      );
      return "manual window clicks";
    };

    try {
      return await manualAttempt();
    } catch (err) {
      ctx.note(`manual craft attempt failed: ${String(err && err.message ? err.message : err).slice(0, 400)}`);
      closeBotWindow();
      await ctx.sleep(500);
      if (countInv("wooden_pickaxe") >= baseCount + 1) {
        ctx.note("manual craft recovered: pickaxe already in inventory despite the reported failure");
        return "manual window clicks (recovered)";
      }
      for (let attempt = 1; attempt <= 2; attempt++) {
        try {
          const tableBlock = bot1.blockAt(vec3(bot1, CRAFT_TABLE.x, CRAFT_TABLE.y, CRAFT_TABLE.z));
          if (!tableBlock || tableBlock.name !== "crafting_table") {
            throw new Error("crafting table block not visible for bot.craft fallback");
          }
          const item = bot1.registry.itemsByName.wooden_pickaxe;
          const recipes = bot1.recipesFor(item.id, null, 1, tableBlock);
          if (!recipes.length) {
            throw new Error(`no ready wooden_pickaxe recipe; inv=[${invDump()}]`);
          }
          await bot1.lookAt(tableBlock.position.offset(0.5, 0.8, 0.5), true);
          await bot1.craft(recipes[0], 1, tableBlock);
        } catch (craftErr) {
          ctx.note(`bot.craft fallback attempt ${attempt} failed: ${craftErr.message}`);
        }
        closeBotWindow();
        await ctx.sleep(400);
        try {
          await waitUntil(
            `wooden_pickaxe after bot.craft attempt ${attempt}`,
            () => countInv("wooden_pickaxe") >= baseCount + 1,
            4_000,
            200
          );
          return `bot.craft fallback attempt ${attempt}`;
        } catch {
          ctx.note(`bot.craft fallback attempt ${attempt}: pickaxe count=${countInv("wooden_pickaxe")} inv=[${invDump()}]`);
        }
      }
      throw new Error(`crafting wooden_pickaxe failed via manual clicks and bot.craft fallback; inv=[${invDump()}]`);
    } finally {
      closeBotWindow();
    }
  }

  // Isolated brush trial: brush the suspicious block until it turns to sand.
  // BrushItem.useOn calls player.startUsingItem(hand); the server then advances
  // brushing every 10 ticks (10 advances = ~100 ticks = ~5s -> sand). Every
  // extra use-on packet re-calls startUsingItem and resets that progress, so
  // this sends ONE use packet per attempt (activateBlock, or one raw
  // block_place fallback) and then waits silently, polling only. At most one
  // retry (use interrupted); the listener's brush watch is 200 ticks = 10s
  // per session, hence 9s waits within a 20s total diagnostic timeout.
  async function tryBrushUntilSand() {
    const pos = BRUSH_POS;
    const startedAt = Date.now();
    const deadline = startedAt + 20_000;
    const ATTEMPT_WAIT_MS = 9_000;
    const POLL_MS = 250;
    let sends = 0;
    let activateSends = 0;
    let rawSends = 0;
    let lastRawSeq = null;
    let attempts = 0;
    let serverSand = false;

    const clientBrushBlock = () => bot1.blockAt(vec3(bot1, pos.x, pos.y, pos.z));
    const isSand = (b) => b && (b.name === "sand" || b.name === "red_sand");
    const isSuspicious = (b) => b && (b.name === "suspicious_sand" || b.name === "suspicious_gravel");
    const result = () => ({
      sends,
      activateSends,
      rawSends,
      lastRawSeq,
      attempts,
      waitedMs: Date.now() - startedAt,
    });

    for (let attempt = 1; attempt <= 2 && Date.now() < deadline; attempt++) {
      attempts = attempt;
      // Briefly wait (sending nothing) for the suspicious block to be visible.
      let cur = clientBrushBlock();
      const visibleDeadline = Math.min(Date.now() + 2_000, deadline);
      while (!isSand(cur) && !isSuspicious(cur) && Date.now() < visibleDeadline) {
        await ctx.sleep(POLL_MS);
        cur = clientBrushBlock();
      }
      if (isSand(cur)) return result();
      if (!isSuspicious(cur)) {
        ctx.note(
          `brush attempt ${attempt}: block not suspicious yet block=${cur ? cur.name : "null"} ` +
            `held=${bot1.heldItem ? bot1.heldItem.name : "none"} window=${bot1.currentWindow ? bot1.currentWindow.type : "none"} ` +
            `pos=${pos.x},${pos.y},${pos.z} botPos=${bot1.entity.position}; not sending`
        );
        continue;
      }
      try {
        await bot1.lookAt(cur.position.offset(0.5, 0.5, 0.5), true);
      } catch (err) {
        ctx.note(
          `brush attempt ${attempt} lookAt failed (${err.message}); still sending the single use packet ` +
            `block=${cur.name} held=${bot1.heldItem ? bot1.heldItem.name : "none"}`
        );
      }
      await ctx.sleep(250);
      // The single use packet for this attempt. The raw block_place fallback
      // keeps the Slice 2A style (hand as "main_hand", shared monotonic
      // placeSeq); face/cursor face the bot side of the block (west face in
      // this arena layout).
      try {
        await bot1.activateBlock(cur);
        activateSends += 1;
        sends += 1;
      } catch (err) {
        ctx.note(
          `brush attempt ${attempt} activateBlock failed (${err.message}); sending one raw block_place fallback ` +
            `block=${cur.name} held=${bot1.heldItem ? bot1.heldItem.name : "none"}`
        );
        try {
          const bp = bot1.entity.position;
          const centerX = pos.x + 0.5;
          const centerZ = pos.z + 0.5;
          let direction;
          let cursorX;
          let cursorY;
          let cursorZ;
          if (bp.y >= pos.y + 1) {
            direction = 1;
            cursorX = 0.5;
            cursorY = 1.0;
            cursorZ = 0.5;
          } else if (Math.abs(bp.x - centerX) >= Math.abs(bp.z - centerZ)) {
            direction = bp.x < centerX ? 4 : 5;
            cursorX = direction === 4 ? 0.0 : 1.0;
            cursorY = 0.5;
            cursorZ = 0.5;
          } else {
            direction = bp.z < centerZ ? 2 : 3;
            cursorX = 0.5;
            cursorY = 0.5;
            cursorZ = direction === 2 ? 0.0 : 1.0;
          }
          placeSeq += 1;
          lastRawSeq = placeSeq;
          bot1._client.write("block_place", {
            hand: "main_hand",
            location: cur.position,
            direction,
            cursorX,
            cursorY,
            cursorZ,
            insideBlock: false,
            worldBorderHit: false,
            sequence: placeSeq,
          });
          rawSends += 1;
          sends += 1;
        } catch (rawErr) {
          ctx.note(
            `brush attempt ${attempt} raw block_place fallback failed (${rawErr.message}); ` +
              `block=${cur.name} held=${bot1.heldItem ? bot1.heldItem.name : "none"}`
          );
        }
      }
      // Wait silently: no further use packets here, as any extra use packet
      // would restart startUsingItem. Only local block reads and the read-only
      // RCON `execute if block` check (a console command, not a bot packet)
      // run during the wait.
      const waitDeadline = Math.min(Date.now() + ATTEMPT_WAIT_MS, deadline);
      const attemptStartedAt = Date.now();
      let lastNoteAt = attemptStartedAt;
      let lastServerCheckAt = attemptStartedAt;
      while (Date.now() < waitDeadline) {
        await ctx.sleep(POLL_MS);
        const nowBlock = clientBrushBlock();
        if (isSand(nowBlock)) return result();
        if (Date.now() - lastServerCheckAt >= 2_000) {
          lastServerCheckAt = Date.now();
          serverSand = await serverBlockIs(pos, "sand", 200, 200);
          if (serverSand) {
            ctx.note(
              `brush: client block=${nowBlock ? nowBlock.name : "null"} but server confirms sand (client cache lag) ` +
                `attempts=${attempts} sends=${sends} activateSends=${activateSends} rawSends=${rawSends} lastRawSeq=${lastRawSeq} waitedMs=${Date.now() - startedAt}`
            );
            return result();
          }
        }
        if (Date.now() - lastNoteAt >= 2_000) {
          lastNoteAt = Date.now();
          ctx.note(
            `brush waiting attempt=${attempt} sends=${sends} activateSends=${activateSends} rawSends=${rawSends} lastRawSeq=${lastRawSeq} ` +
              `waitedMs=${Date.now() - startedAt} attemptWaitedMs=${Date.now() - attemptStartedAt} ` +
              `block=${nowBlock ? nowBlock.name : "null"} held=${bot1.heldItem ? bot1.heldItem.name : "none"} ` +
              `window=${bot1.currentWindow ? bot1.currentWindow.type : "none"} pos=${pos.x},${pos.y},${pos.z} botPos=${bot1.entity.position}`
          );
        }
      }
      const endBlock = clientBrushBlock();
      ctx.note(
        `brush attempt ${attempt} ended without sand block=${endBlock ? endBlock.name : "null"} ` +
          `sends=${sends} activateSends=${activateSends} rawSends=${rawSends} lastRawSeq=${lastRawSeq} ` +
          `waitedMs=${Date.now() - startedAt} held=${bot1.heldItem ? bot1.heldItem.name : "none"} ` +
          `window=${bot1.currentWindow ? bot1.currentWindow.type : "none"} pos=${pos.x},${pos.y},${pos.z} botPos=${bot1.entity.position}`
      );
    }
    const clientBlock = clientBrushBlock();
    if (isSand(clientBlock)) return result();
    serverSand = await serverBlockIs(pos, "sand", 1_500);
    if (serverSand) {
      ctx.note(
        `brush: client block=${clientBlock ? clientBlock.name : "null"} but server confirms sand (client cache lag) ` +
          `attempts=${attempts} sends=${sends} activateSends=${activateSends} rawSends=${rawSends} lastRawSeq=${lastRawSeq} waitedMs=${Date.now() - startedAt}`
      );
      return result();
    }
    const data = await blockDataText(pos).catch((err) => `data get failed: ${err.message}`);
    throw new Error(
      `brush did not turn suspicious block into sand within 20s at ${pos.x},${pos.y},${pos.z}: ` +
        `clientBlock=${clientBlock ? clientBlock.name : "null"} serverSand=${serverSand} attempts=${attempts} sends=${sends} ` +
        `activateSends=${activateSends} rawSends=${rawSends} lastRawSeq=${lastRawSeq} waitedMs=${Date.now() - startedAt} ` +
        `singleSendPerAttempt=true attemptWaitMs=${ATTEMPT_WAIT_MS} pollMs=${POLL_MS} ` +
        `held=${bot1.heldItem ? bot1.heldItem.name : "none"} window=${bot1.currentWindow ? bot1.currentWindow.type : "none"} ` +
        `pos=${pos.x},${pos.y},${pos.z} botPos=${bot1.entity.position} blockData=${data.slice(0, 200)} inv=[${invDump()}]`
    );
  }

  try {
    await ctx.step("1. プラグイン有効・ボット参加・fixture=false・life.db・Wave 2 Slice 3 起動ログ", async () => {
      const pluginsOut = strip(await ctx.rcon.command("plugins"));
      // FuguFishing is REQUIRED: this scenario verifies coexistence on the baseline
      // server where FuguFishing is installed/enabled. Absence is a hard FAIL.
      for (const name of ["FuguLife", "FuguCombat", "FuguEnchantBridge", "FuguRpg", "FuguFishing"]) {
        if (!pluginsOut.includes(name)) {
          throw new Error(
            `expected plugin ${name} enabled in plugins output (FuguFishing coexistence is required on this baseline): ${pluginsOut.slice(0, 600)}`
          );
        }
      }
      const hasFuguFishing = pluginsOut.includes("FuguFishing");
      ctx.note(`FuguFishing enabled=${hasFuguFishing} (required coexistence baseline confirmed via plugins list)`);
      const logText = ctx.log.textSince(0);
      for (const pattern of [
        /Error occurred while enabling FuguLife/,
        /Error occurred while enabling FuguCombat/,
        /FuguLife の DB を開けませんでした/,
      ]) {
        if (pattern.test(logText)) throw new Error(`startup failure found: ${pattern}`);
      }
      if (!/FuguLife Wave 2 Slice \d+/.test(logText)) {
        throw new Error("FuguLife startup log does not contain 'FuguLife Wave 2 Slice <n>' (Slice 3/4 wiring not enabled?)");
      }
      if (!fs.existsSync(lifeConfig)) {
        throw new Error(
          `missing config: ${lifeConfig} (plugins/FuguLife/config.yml must already exist in the slot before the run; ` +
            `the overlay swap edits that existing file)`
        );
      }
      const cfg = fs.readFileSync(lifeConfig, "utf8");
      if (!/verification-fixture:\s*false/.test(cfg)) {
        throw new Error("FuguLife/config.yml must keep verification-fixture: false");
      }
      const explorerLine = cfg.split(/\r?\n/).find((line) => /^\s*explorer-allowed-worlds\s*:/.test(line)) || "";
      if (!/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/i.test(explorerLine)) {
        throw new Error(
          `FuguLife/config.yml explorer-allowed-worlds must carry the verification world UUID ` +
            `(commander must pre-fill that fixed UUID into overlays/b245b-life-slice3-fugulife.yml before the run; ` +
            `live-test.ps1 does not replace it) (got: ${explorerLine.trim() || "missing key"})`
        );
      }
      ctx.note(`explorer-allowed-worlds line: ${explorerLine.trim()}`);

      await ctx.rcon.command("difficulty peaceful");
      await ctx.sleep(400);
      bot1 = await ctx.bots.join(BOT1, 90_000);
      await ctx.rcon.command(`effect give ${BOT1} resistance 300 4 true`);
      bot2 = await ctx.bots.join(BOT2, 90_000);
      await ctx.rcon.command(`effect give ${BOT2} resistance 300 4 true`);
      bot2.physicsEnabled = false;
      for (const cmd of [
        `forceload add ${ARENA_FILL.x0} ${ARENA_FILL.z0} ${ARENA_FILL.x1} ${ARENA_FILL.z1}`,
        `gamemode survival ${BOT1}`,
        `gamemode survival ${BOT2}`,
        `clear ${BOT1}`,
        `clear ${BOT2}`,
        `effect clear ${BOT1}`,
        `effect clear ${BOT2}`,
      ]) {
        await ctx.rcon.command(cmd);
      }
      await ctx.sleep(700);
      for (const cmd of [
        `fill ${ARENA_FILL.x0} 150 ${ARENA_FILL.z0} ${ARENA_FILL.x1} 150 ${ARENA_FILL.z1} minecraft:stone`,
        `fill ${ARENA_FILL.x0} 151 ${ARENA_FILL.z0} ${ARENA_FILL.x1} 156 ${ARENA_FILL.z1} minecraft:air`,
        `tp ${BOT1} 50000.5 151 50000.5 0 0`,
        // bot2 waits on dry floor WEST of the pool (BOT2_WAIT), never inside the
        // step-3 water, so it cannot drown while idling.
        `tp ${BOT2} ${BOT2_WAIT.x} ${BOT2_WAIT.y} ${BOT2_WAIT.z} 0 0`,
      ]) {
        const reply = strip(await ctx.rcon.command(cmd));
        if (!/Teleported/i.test(cmd) && /not loaded|error|invalid|unknown|failed/i.test(reply)) {
          throw new Error(`arena prep command failed: ${cmd} -> ${reply.slice(0, 160)}`);
        }
      }
      await ctx.rcon.command(`give ${BOT1} minecraft:diamond_pickaxe 1`);
      await ctx.rcon.command(`effect give ${BOT1} resistance 300 4 true`);
      await ctx.rcon.command(`effect give ${BOT2} resistance 300 4 true`);
      await waitUntil("pickaxe in inventory", () => {
        return bot1.inventory.items().some((it) => String(it.name).includes("diamond_pickaxe"));
      }, 8_000, 200);
      const tool = bot1.inventory.items().find((it) => String(it.name).includes("diamond_pickaxe"));
      await bot1.equip(tool, "hand");
      await ctx.sleep(400);

      await waitUntil("life.db basic tables + job rows", () => {
        if (!fs.existsSync(lifeDb)) throw new Error("life.db not created");
        const tables = new Set(
          lQuery("SELECT name FROM sqlite_master WHERE type='table'").map((r) => r.name)
        );
        for (const req of ["life_activity_parents", "life_activity_branch_reservations", "life_payout_outbox", "life_job_progress", "life_first_discovery_chunks"]) {
          if (!tables.has(req)) throw new Error(`life.db missing table ${req}`);
        }
        const jobs = scalar("SELECT COUNT(*) AS c FROM life_job_progress WHERE player_uuid=?", [uuid1]);
        if (jobs !== 7) throw new Error(`jobs=${jobs} expected=7`);
        return true;
      }, 25_000, 500);

      ctx.note(
        `bot1 pos=${JSON.stringify(bot1.entity.position)} mode=${bot1.game.gameMode} held=${bot1.heldItem ? bot1.heldItem.name : "none"} explorerWorlds=${explorerLine.trim()}`
      );
      assertNoFuguLogErrors("startup");
      return `plugins ok (FuguFishing=${hasFuguFishing}), joined ${BOT1}/${BOT2}, fixture=false, Slice 3 startup log, life.db tables+jobs=7, arena at ${ARENA_X},${ARENA_Y},${ARENA_Z}`;
    }, 180_000);

    await ctx.step("2a. 農林料理師 作物収穫 (farm_crop_harvest 7C/5XP・RUNEなし)", async () => {
      const resetCrop = async () => {
        await ctx.rcon.command(
          `execute in minecraft:overworld run setblock ${CROP_FARMLAND.x} ${CROP_FARMLAND.y} ${CROP_FARMLAND.z} minecraft:farmland`
        );
        await ctx.rcon.command(
          `execute in minecraft:overworld run setblock ${CROP_WHEAT.x} ${CROP_WHEAT.y} ${CROP_WHEAT.z} minecraft:wheat[age=7]`
        );
      };
      await resetCrop();
      await ctx.sleep(300);
      const baseline = captureBaseline("farm_crop_harvest", 1);
      await tpBot(50001.5, 151, 50002.5, -90, 0);
      await equipByName("diamond_pickaxe");
      await digBlockAndConfirmAir({
        pos: CROP_WHEAT,
        expectedNames: ["wheat"],
        label: "mature wheat",
        resetBlock: resetCrop,
      });
      const verified = await verifyActionReward({
        label: "crop harvest",
        actionKey: "farm_crop_harvest",
        jobId: 1,
        canonicalGross: 700,
        canonicalXp: 5,
        canonicalRune: 0,
        withRune: false,
        baseline,
      });
      await noteListenerLifeXpDelta("crop harvest", baseline.lifeXpValues);
      assertNoFuguLogErrors("crop harvest");
      return formatVerified("crop harvest via bot.dig", verified);
    }, 120_000);

    await ctx.step("2b. 農林料理師 原木伐採 (farm_log_break 7C/5XP・RUNEなし)", async () => {
      const resetLog = async () => {
        await ctx.rcon.command(
          `execute in minecraft:overworld run setblock ${LOG_POS.x} ${LOG_POS.y} ${LOG_POS.z} minecraft:oak_log`
        );
      };
      await resetLog();
      await ctx.sleep(300);
      const baseline = captureBaseline("farm_log_break", 1);
      await tpBot(50002.5, 151, 50002.5, -90, 0);
      await equipByName("diamond_pickaxe");
      await digBlockAndConfirmAir({
        pos: LOG_POS,
        expectedNames: ["oak_log"],
        label: "oak log",
        resetBlock: resetLog,
      });
      const verified = await verifyActionReward({
        label: "log break",
        actionKey: "farm_log_break",
        jobId: 1,
        canonicalGross: 700,
        canonicalXp: 5,
        canonicalRune: 0,
        withRune: false,
        baseline,
      });
      await noteListenerLifeXpDelta("log break", baseline.lifeXpValues);
      assertNoFuguLogErrors("log break");
      return formatVerified("log break via bot.dig", verified);
    }, 120_000);

    await ctx.step("2c. 農林料理師 竹伐採 (farm_bamboo_break 1C/1XP・RUNE枝 reserved=0)", async () => {
      const resetBamboo = async () => {
        await ctx.rcon.command(
          `execute in minecraft:overworld run setblock ${BAMBOO_DIRT.x} ${BAMBOO_DIRT.y} ${BAMBOO_DIRT.z} minecraft:dirt`
        );
        await ctx.rcon.command(
          `execute in minecraft:overworld run setblock ${BAMBOO_LOWER.x} ${BAMBOO_LOWER.y} ${BAMBOO_LOWER.z} minecraft:bamboo`
        );
        await ctx.rcon.command(
          `execute in minecraft:overworld run setblock ${BAMBOO_DIG.x} ${BAMBOO_DIG.y} ${BAMBOO_DIG.z} minecraft:bamboo`
        );
        await ctx.rcon.command(
          `execute in minecraft:overworld run setblock ${BAMBOO_TOP.x} ${BAMBOO_TOP.y} ${BAMBOO_TOP.z} minecraft:bamboo`
        );
      };
      await resetBamboo();
      await ctx.sleep(300);
      const baseline = captureBaseline("farm_bamboo_break", 1);
      await tpBot(50003.5, 151, 50002.5, -90, 0);
      await equipByName("diamond_pickaxe");
      await digBlockAndConfirmAir({
        pos: BAMBOO_DIG,
        expectedNames: ["bamboo"],
        label: "bamboo segment",
        resetBlock: resetBamboo,
      });
      const verified = await verifyActionReward({
        label: "bamboo break",
        actionKey: "farm_bamboo_break",
        jobId: 1,
        canonicalGross: 100,
        canonicalXp: 1,
        canonicalRune: 0,
        withRune: true,
        baseline,
      });
      await assertLifeXpUnchanged("bamboo break (reserved_rune_xp=0, no LifeRuneListener cover)", baseline.lifeXpValues);
      assertNoFuguLogErrors("bamboo break");
      return formatVerified("bamboo break via bot.dig", verified);
    }, 120_000);

    await ctx.step("2d. 農林料理師 畜産 (farm_livestock 搾乳必須・毛刈り/繁殖は可能時)", async () => {
      const notes = [];

      // --- milk (mandatory) ---
      await ctx.rcon.command(
        `execute positioned ${COW_SUMMON.x} ${COW_SUMMON.y} ${COW_SUMMON.z} run kill @e[type=minecraft:cow,distance=..8]`
      );
      const milkReply = strip(
        await ctx.rcon.command(
          `summon minecraft:cow ${COW_SUMMON.x} ${COW_SUMMON.y} ${COW_SUMMON.z} {NoAI:1b,Tags:["${TAG_COW}"]}`
        )
      );
      ctx.note(`summon milk cow: ${milkReply.slice(0, 160)}`);
      await ctx.sleep(800);
      await tpBot(50004.5, 151, 50002.5, -90, 0);
      await giveAndWait("bucket", 1);
      await equipByName("bucket", { requireHeld: true });
      const milkBaseline = captureBaseline("farm_livestock", 1);
      const baseMilkBuckets = countInv("milk_bucket");
      let milkDone = false;
      for (let attempt = 1; attempt <= 3 && !milkDone; attempt++) {
        const cow = await waitUntil(
          `milk cow visible (attempt ${attempt})`,
          () => findEntities("cow", 8)[0] || null,
          8_000,
          200
        );
        await bot1.lookAt(cow.position.offset(0, 0.8, 0), true);
        try {
          await bot1.activateEntity(cow);
        } catch (err) {
          ctx.note(`milk activateEntity attempt ${attempt} failed: ${err.message}`);
        }
        await ctx.sleep(600);
        milkDone = countInv("milk_bucket") > baseMilkBuckets;
        ctx.note(
          `milk attempt ${attempt}: milk_bucket=${countInv("milk_bucket")} bucket=${countInv("bucket")} held=${bot1.heldItem ? bot1.heldItem.name : "none"} cowPos=${cow.position}`
        );
        if (!milkDone) await equipByName("bucket", { requireHeld: true }).catch(() => {});
      }
      if (!milkDone) {
        throw new Error(
          `milking did not deliver a milk_bucket after 3 activateEntity attempts ` +
            `(botPos=${bot1.entity.position} held=${bot1.heldItem ? bot1.heldItem.name : "none"} inv=[${invDump()}])`
        );
      }
      const milkVerified = await verifyActionReward({
        label: "livestock milk",
        actionKey: "farm_livestock",
        jobId: 1,
        canonicalGross: 1000,
        // First livestock grant: base 15 halved to 7 (5,000 carry rem), rune floor(7*30/100)=2.
        canonicalXp: 7,
        canonicalRune: 2,
        withRune: true,
        baseline: milkBaseline,
      });
      await waitLifeXpGain("livestock milk", milkBaseline.lifeXpValues, milkVerified.expectedRune);
      notes.push(formatVerified("milk via bucket+activateEntity", milkVerified));
      await killTagged(TAG_COW);
      await ctx.sleep(300);

      // --- shear (best-effort: observed parent is fully verified below, absence noted;
      // a verification failure after observation is NOT swallowed by this catch) ---
      let shearStatus;
      let shearBaseline = null;
      let shearObserved = false;
      try {
        await ctx.rcon.command(
          `execute positioned ${SHEEP_SUMMON.x} ${SHEEP_SUMMON.y} ${SHEEP_SUMMON.z} run kill @e[type=minecraft:sheep,distance=..8]`
        );
        const sheepReply = strip(
          await ctx.rcon.command(
            `summon minecraft:sheep ${SHEEP_SUMMON.x} ${SHEEP_SUMMON.y} ${SHEEP_SUMMON.z} {NoAI:1b,Tags:["${TAG_SHEEP}"]}`
          )
        );
        ctx.note(`summon shear sheep: ${sheepReply.slice(0, 160)}`);
        await ctx.sleep(800);
        await tpBot(50006.5, 151, 50002.5, -90, 0);
        await giveAndWait("shears", 1);
        await equipByName("shears", { requireHeld: true });
        shearBaseline = captureBaseline("farm_livestock", 1);
        for (let attempt = 1; attempt <= 2 && !shearObserved; attempt++) {
          const sheep = await waitUntil(
            `shear sheep visible (attempt ${attempt})`,
            () => findEntities("sheep", 8)[0] || null,
            8_000,
            200
          );
          await bot1.lookAt(sheep.position.offset(0, 0.8, 0), true);
          try {
            await bot1.activateEntity(sheep);
          } catch (err) {
            ctx.note(`shear activateEntity attempt ${attempt} failed: ${err.message}`);
          }
          await ctx.sleep(500);
          shearObserved = await waitForNewParent(shearBaseline, "farm_livestock", 1, 6_000);
          ctx.note(
            `shear attempt ${attempt}: parentObserved=${shearObserved} held=${bot1.heldItem ? bot1.heldItem.name : "none"} sheepPos=${sheep.position}`
          );
        }
      } catch (err) {
        if (!shearObserved) {
          shearStatus = `shear skipped (${String(err && err.message ? err.message : err).slice(0, 240)})`;
        } else {
          ctx.note(`shear setup threw after parent observed (verification still runs): ${err.message}`);
        }
      }
      if (shearObserved) {
        const shearVerified = await verifyActionReward({
          label: "livestock shear",
          actionKey: "farm_livestock",
          jobId: 1,
          canonicalGross: 1000,
          // Second livestock grant consumes milk's 5,000 carry: gained 8, rune floor(8*30/100)=2.
          canonicalXp: 8,
          canonicalRune: 2,
          withRune: true,
          baseline: shearBaseline,
        });
        await waitLifeXpGain("livestock shear", shearBaseline.lifeXpValues, shearVerified.expectedRune);
        shearStatus = `shear verified (${shearVerified.row.business_id} gross=${shearVerified.row.gross_minor} CONFIRMED)`;
      } else if (!shearStatus) {
        shearStatus =
          `shear skipped (no farm_livestock parent observed after 2 activateEntity attempts; ` +
          `held=${bot1.heldItem ? bot1.heldItem.name : "none"} botPos=${bot1.entity.position})`;
      }
      ctx.note(shearStatus);
      await killTagged(TAG_SHEEP);
      await ctx.sleep(300);

      // --- breed (best-effort: observed parent is fully verified below, absence noted;
      // a verification failure after observation is NOT swallowed by this catch) ---
      let breedStatus;
      let breedBaseline = null;
      let breedObserved = false;
      try {
        await ctx.rcon.command(
          `execute positioned ${BREED_COW_A.x} ${BREED_COW_A.y} ${BREED_COW_A.z} run kill @e[type=minecraft:cow,distance=..10]`
        );
        for (const spot of [BREED_COW_A, BREED_COW_B]) {
          const reply = strip(
            await ctx.rcon.command(
              `summon minecraft:cow ${spot.x} ${spot.y} ${spot.z} {Tags:["${TAG_BREED}"]}`
            )
          );
          ctx.note(`summon breed cow at ${spot.x},${spot.z}: ${reply.slice(0, 120)}`);
        }
        await ctx.sleep(1_200);
        await tpBot(50005.4, 151, 50003.4, 0, 0);
        await giveAndWait("wheat", 4);
        await equipByName("wheat", { requireHeld: true });
        breedBaseline = captureBaseline("farm_livestock", 1);
        const feedCow = async (cow) => {
          try {
            await bot1.lookAt(cow.position.offset(0, 0.8, 0), true);
            await bot1.activateEntity(cow);
          } catch (err) {
            ctx.note(`breed feed activateEntity failed: ${err.message}`);
          }
          await ctx.sleep(400);
        };
        for (let round = 1; round <= 2 && !breedObserved; round++) {
          const cows = await waitUntil(
            `breed cows visible (round ${round})`,
            () => {
              const found = findEntities("cow", 10);
              return found.length >= 2 ? found.slice(0, 2) : null;
            },
            8_000,
            200
          );
          for (const cow of cows) await feedCow(cow);
          breedObserved = await waitForNewParent(breedBaseline, "farm_livestock", 1, 8_000);
          ctx.note(`breed round ${round}: parentObserved=${breedObserved} wheat=${countInv("wheat")} held=${bot1.heldItem ? bot1.heldItem.name : "none"}`);
          if (!breedObserved) await equipByName("wheat", { requireHeld: true }).catch(() => {});
        }
      } catch (err) {
        if (!breedObserved) {
          breedStatus = `breed skipped (${String(err && err.message ? err.message : err).slice(0, 240)})`;
        } else {
          ctx.note(`breed setup threw after parent observed (verification still runs): ${err.message}`);
        }
      }
      if (breedObserved) {
        const breedVerified = await verifyActionReward({
          label: "livestock breed",
          actionKey: "farm_livestock",
          jobId: 1,
          canonicalGross: 1000,
          // Carry sequence after milk (7, carry 5,000): breed gains 7 if shear was
          // observed (8, carry consumed), otherwise 8. Rune is 2 either way.
          canonicalXp: shearObserved ? 7 : 8,
          canonicalRune: 2,
          withRune: true,
          baseline: breedBaseline,
        });
        await waitLifeXpGain("livestock breed", breedBaseline.lifeXpValues, breedVerified.expectedRune);
        breedStatus = `breed verified (${breedVerified.row.business_id} gross=${breedVerified.row.gross_minor} CONFIRMED)`;
      } else if (!breedStatus) {
        breedStatus =
          `breed skipped (no farm_livestock parent observed after 2 feeding rounds; ` +
          `held=${bot1.heldItem ? bot1.heldItem.name : "none"} botPos=${bot1.entity.position})`;
      }
      ctx.note(breedStatus);
      await killTagged(TAG_BREED);
      try {
        await ctx.rcon.command(
          `execute positioned ${BREED_COW_A.x} ${BREED_COW_A.y} ${BREED_COW_A.z} run kill @e[type=minecraft:cow,distance=..10]`
        );
      } catch {
        // ignore breed cleanup failure; tagged kill above already ran
      }
      await ctx.sleep(300);

      assertNoFuguLogErrors("livestock");
      return `${notes[0]}; ${shearStatus}; ${breedStatus}`;
    }, 300_000);

    await ctx.step("3. 漁師 バニラ釣果 (fish_vanilla_catch 12C/9XP・RUNEなし)", async () => {
      // Sealed tank: the old open pool had no perimeter walls, so the placed
      // water flowed out, pushed bot1 west (x~49998.5) and left the bobber in
      // running water outside the pool - every cast bit but never caught.
      // Clear the whole tank footprint first, build stone perimeter walls,
      // fill the water, then replace the centre column with a stone pillar
      // (blocks at y=151/152) whose top (y=153) bot1 stands on, above the
      // water surface (y=152 blocks, surface at y=153), so bot1 is never
      // pushed by flowing water and casts east into still water.
      const tankSetup = [
        "fill 50004 151 50003 50014 153 50012 minecraft:air",
        "fill 50005 151 50004 50005 152 50011 minecraft:stone",
        "fill 50013 151 50004 50013 152 50011 minecraft:stone",
        "fill 50005 151 50004 50013 152 50004 minecraft:stone",
        "fill 50005 151 50011 50013 152 50011 minecraft:stone",
        "fill 50006 151 50005 50012 152 50010 minecraft:water",
        "setblock 50008 151 50007 minecraft:stone",
        "setblock 50008 152 50007 minecraft:stone",
      ];
      for (const setupCmd of tankSetup) {
        const setupReply = strip(await ctx.rcon.command(setupCmd));
        if (/error|invalid|unknown|failed/i.test(setupReply)) {
          throw new Error(`sealed fishing tank setup failed (${setupCmd}): ${setupReply.slice(0, 160)}`);
        }
      }
      await ctx.sleep(400);
      const baseline = captureBaseline("fish_vanilla_catch", 2);
      // Slice 4: with FuguFishing enabled + fugu.fishing.use, a real catch is
      // recorded as fish_species_<rarity> instead of fish_vanilla_catch, so
      // seed those existing parent ids into the baseline before casting too.
      for (const r of lQuery(
        "SELECT canonical_parent_id FROM life_activity_parents WHERE player_uuid=? AND action_key IN (?, ?, ?, ?, ?)",
        [uuid1, "fish_species_common", "fish_species_uncommon", "fish_species_rare", "fish_species_epic", "fish_species_legendary"]
      )) {
        baseline.parentIds.add(r.canonical_parent_id);
      }
      await tpBot(50008.5, 153, 50007.5, -90, 30);
      await ctx.rcon.command(`effect give ${BOT1} resistance 300 4 true`);
      const fishResult = await fishOneCatch();
      ctx.note(`fishing real catch path completed: cast=${fishResult.cast} bite=${fishResult.biteTrigger} caught=${fishResult.caught} inv=[${invDump()}]`);
      // xp = non-main Lv1 gained XP (base tier XP 18/38/82/150/220 halved under B-284); minor unchanged.
      const dedicatedFishingTable = {
        fish_species_common: { minor: 1200, xp: 9 },
        fish_species_uncommon: { minor: 2500, xp: 19 },
        fish_species_rare: { minor: 5500, xp: 41 },
        fish_species_epic: { minor: 10000, xp: 75 },
        fish_species_legendary: { minor: 18000, xp: 110 },
      };
      const newFishingParents = await waitUntil(
        "new fishing parent (fish_vanilla_catch or fish_species_*)",
        () => {
          const rows = lQuery(
            "SELECT canonical_parent_id, action_key FROM life_activity_parents WHERE player_uuid=? AND job_id=? AND (action_key='fish_vanilla_catch' OR action_key LIKE 'fish_species_%')",
            [uuid1, 2]
          ).filter((r) => !baseline.parentIds.has(r.canonical_parent_id));
          return rows.length >= 1 ? rows : null;
        },
        30_000,
        250
      );
      if (newFishingParents.length !== 1) {
        throw new Error(
          `new fishing parents=${newFishingParents.length} expected=1 (${newFishingParents.map((r) => r.action_key).join(",")})`
        );
      }
      const detectedActionKey = newFishingParents[0].action_key;
      let verified;
      let route;
      if (detectedActionKey === "fish_vanilla_catch") {
        route = "vanilla fallback";
        verified = await verifyActionReward({
          label: "vanilla fishing",
          actionKey: "fish_vanilla_catch",
          jobId: 2,
          canonicalGross: 1200,
          canonicalXp: 9,
          canonicalRune: 0,
          withRune: false,
          baseline,
          timeoutMs: 30_000,
        });
      } else if (dedicatedFishingTable[detectedActionKey]) {
        route = "FuguFishing dedicated priority";
        const expected = dedicatedFishingTable[detectedActionKey];
        verified = await verifyActionReward({
          label: "dedicated fishing",
          actionKey: detectedActionKey,
          jobId: 2,
          canonicalGross: expected.minor,
          canonicalXp: expected.xp,
          canonicalRune: 0,
          withRune: false,
          baseline,
          timeoutMs: 30_000,
        });
      } else {
        throw new Error(`unexpected new fishing parent action_key=${detectedActionKey}`);
      }
      await noteListenerLifeXpDelta("vanilla fishing", baseline.lifeXpValues);
      assertNoFuguLogErrors("fishing");
      return formatVerified(`${route} catch via real casts (route=${route}, cast=${fishResult.cast}, bite=${fishResult.biteTrigger}, caughtItem=${fishResult.caught})`, verified);
    }, 360_000);

    await ctx.step("4. 鍛冶職人 装備クラフト (craft_equipment_basic 15C/10XP・count=1)", async () => {
      await ctx.rcon.command(
        `execute in minecraft:overworld run setblock ${CRAFT_TABLE.x} ${CRAFT_TABLE.y} ${CRAFT_TABLE.z} minecraft:crafting_table`
      );
      await ctx.sleep(300);
      const baseline = captureBaseline("craft_equipment_basic", 3);
      const basePickaxes = countInv("wooden_pickaxe");
      await tpBot(50007.5, 151, 50002.5, -90, 0);
      await giveAndWait("oak_planks", 8);
      await giveAndWait("stick", 4);
      const via = await craftWoodenPickaxeOnce(basePickaxes);
      const verified = await verifyActionReward({
        label: "craft wooden_pickaxe",
        actionKey: "craft_equipment_basic",
        jobId: 3,
        canonicalGross: 1500,
        canonicalXp: 10,
        canonicalRune: 3,
        withRune: true,
        baseline,
      });
      await waitLifeXpGain("craft wooden_pickaxe", baseline.lifeXpValues, verified.expectedRune);
      assertNoFuguLogErrors("crafting");
      return `${formatVerified(`wooden_pickaxe crafted via ${via} (pickaxe ${basePickaxes}->${countInv("wooden_pickaxe")})`, verified)}`;
    }, 180_000);

    await ctx.step("5a. 建築士 建材設置 (arch_modern_place 3C/2XP・RUNEなし)", async () => {
      const baseline = captureBaseline("arch_modern_place", 5);
      await giveAndWait("stone_bricks", 4);
      await tpBot(50001.5, 151, 49998.5, -90, 0);
      const placed = await placePlayerBlock({
        targetPos: ARCH_POS_1,
        floorPos: ARCH_FLOOR_1,
        floorName: "stone",
        material: "stone_bricks",
        label: "arch place 1",
      });
      if (!placed) {
        throw new Error(`bot could not player-place stone_bricks at ${ARCH_POS_1.x},${ARCH_POS_1.y},${ARCH_POS_1.z} (BlockPlaceEvent route not proven)`);
      }
      const verified = await verifyActionReward({
        label: "architect placement",
        actionKey: "arch_modern_place",
        jobId: 5,
        canonicalGross: 300,
        canonicalXp: 2,
        canonicalRune: 0,
        withRune: false,
        baseline,
      });
      await noteListenerLifeXpDelta("architect placement", baseline.lifeXpValues);
      assertNoFuguLogErrors("architect placement");
      return formatVerified("stone_bricks player-placed via placeBlock", verified);
    }, 180_000);

    await ctx.step("5b. 建築士 反ファーム (自己破壊同素材60秒再設置は無報酬)", async () => {
      const baseParents = actionParentCount("arch_modern_place", 5);
      const baseLifePay = lifePayCount();
      const baseXp = jobXpNow(5);
      if (baseParents === null || baseLifePay === null || baseXp === null) {
        throw new Error(`arch anti-farm baseline missing parents=${baseParents} LIFE_PAY=${baseLifePay} jobXp=${baseXp}`);
      }
      ctx.note(`arch anti-farm baseline parents=${baseParents} LIFE_PAY=${baseLifePay} job5Xp=${baseXp}`);

      // Break the just-rewarded placed block (BlockBreakEvent records same-material history),
      // then immediately re-place stone_bricks at a different coordinate (<60s).
      await tpBot(50001.5, 151, 49998.5, -90, 0);
      await equipByName("diamond_pickaxe").catch(() => {});
      await digBlockAndConfirmAir({
        pos: ARCH_POS_1,
        expectedNames: ["stone_bricks"],
        label: "self-broken stone_bricks",
        resetBlock: null,
      });
      await ctx.sleep(300);
      await tpBot(50002.5, 151, 49998.5, -90, 0);
      const replaced = await placePlayerBlock({
        targetPos: ARCH_POS_2,
        floorPos: ARCH_FLOOR_2,
        floorName: "stone",
        material: "stone_bricks",
        label: "arch replace (offset target)",
      });
      if (!replaced) {
        throw new Error(`bot could not re-place stone_bricks at ${ARCH_POS_2.x},${ARCH_POS_2.y},${ARCH_POS_2.z} after self-break (offset proof incomplete)`);
      }
      // Grace period for any (wrongful) async DB recording before asserting zero growth.
      await ctx.sleep(4_000);
      const afterParents = actionParentCount("arch_modern_place", 5);
      const afterLifePay = lifePayCount();
      const afterXp = jobXpNow(5);
      if (afterParents !== baseParents) {
        throw new Error(`arch anti-farm violated: arch parents ${baseParents}->${afterParents} (self-break same-material re-place within 60s rewarded)`);
      }
      if (afterLifePay !== baseLifePay) {
        throw new Error(`arch anti-farm violated: LIFE_PAY ${baseLifePay}->${afterLifePay} (offset re-place paid out)`);
      }
      if (afterXp !== baseXp) {
        throw new Error(`arch anti-farm violated: job5 total_xp ${baseXp}->${afterXp} (offset re-place granted XP)`);
      }
      assertNoFuguLogErrors("architect anti-farm");
      return (
        `placed block at ${ARCH_POS_1.x},${ARCH_POS_1.y},${ARCH_POS_1.z} dug, same material re-placed at ` +
        `${ARCH_POS_2.x},${ARCH_POS_2.y},${ARCH_POS_2.z} within 60s: parents ${baseParents}->${afterParents}, ` +
        `LIFE_PAY ${baseLifePay}->${afterLifePay}, job5Xp ${baseXp}->${afterXp} (60s self-break offset ok)`
      );
    }, 180_000);

    await ctx.step("6a. 探検家 初踏破 (explore_chunk 15C/10XP・同チャンク再訪なし)", async () => {
      const baseline = captureBaseline("explore_chunk", 6);
      await tpBot(EXPLORE_DEST.x, EXPLORE_DEST.y, EXPLORE_DEST.z, -90, 0);
      await nudgeMove(450);
      await ctx.sleep(800);
      const verified = await verifyActionReward({
        label: "explorer first chunk",
        actionKey: "explore_chunk",
        jobId: 6,
        canonicalGross: 1500,
        canonicalXp: 10,
        canonicalRune: 3,
        withRune: true,
        baseline,
      });
      await waitLifeXpGain("explorer first chunk", baseline.lifeXpValues, verified.expectedRune);
      const discoveryRows = lQuery(
        "SELECT player_uuid, world_uuid, chunk_x, chunk_z, canonical_parent_id FROM life_first_discovery_chunks WHERE canonical_parent_id=?",
        [verified.parent.canonical_parent_id]
      );
      if (discoveryRows.length !== 1) {
        throw new Error(`explore_chunk discovery rows=${discoveryRows.length} expected=1 for parent ${verified.parent.canonical_parent_id.slice(0, 12)}`);
      }
      const row = discoveryRows[0];
      if (String(row.player_uuid).toLowerCase() !== uuid1.toLowerCase()) {
        throw new Error(`discovery player_uuid=${row.player_uuid} expected=${uuid1}`);
      }
      if (Number(row.chunk_x) !== EXPLORE_DEST.chunkX || Number(row.chunk_z) !== EXPLORE_DEST.chunkZ) {
        throw new Error(`discovery chunk=${row.chunk_x},${row.chunk_z} expected=${EXPLORE_DEST.chunkX},${EXPLORE_DEST.chunkZ} (botPos=${bot1.entity.position})`);
      }
      if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(String(row.world_uuid))) {
        throw new Error(`discovery world_uuid malformed: ${row.world_uuid}`);
      }
      // The discovery world must be one of the explorer-allowed-worlds UUIDs in the
      // SERVER's plugins/FuguLife/config.yml (case-insensitive). A mismatch means
      // the overlay placeholder was never replaced with the verification world UUID.
      const serverCfg = fs.readFileSync(lifeConfig, "utf8");
      const cfgLines = serverCfg.split(/\r?\n/);
      const allowedUuids = [];
      const explorerAt = cfgLines.findIndex((line) => /^\s*explorer-allowed-worlds\s*:/.test(line));
      if (explorerAt >= 0) {
        const uuidRe = /[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/gi;
        for (let i = explorerAt; i < cfgLines.length; i++) {
          const line = cfgLines[i];
          if (i > explorerAt && /^\S/.test(line)) break; // next top-level key
          for (const m of line.matchAll(uuidRe)) allowedUuids.push(m[0]);
        }
      }
      const allowedLower = allowedUuids.map((u) => u.toLowerCase());
      if (allowedLower.length === 0) {
        throw new Error(
          `FuguLife/config.yml explorer-allowed-worlds carries no UUID to match discovery world_uuid=${row.world_uuid} ` +
            `(commander must pre-fill the verification world UUID in the overlay before the run)`
        );
      }
      if (!allowedLower.includes(String(row.world_uuid).toLowerCase())) {
        throw new Error(
          `discovery world_uuid mismatch: life_first_discovery_chunks.world_uuid=${row.world_uuid} is not in ` +
            `server config explorer-allowed-worlds=[${allowedUuids.join(",")}] (case-insensitive match required; ` +
            `overlay UUID must equal the verification world UUID)`
        );
      }
      ctx.note(
        `discovery row world=${row.world_uuid} chunk=${row.chunk_x},${row.chunk_z} ` +
          `matches server explorer-allowed-worlds=[${allowedUuids.join(",")}]`
      );

      // Duplicate revisit: return to the arena chunk, let any arena-chunk discovery settle,
      // snapshot counts, re-enter the destination chunk and expect zero growth.
      await tpBot(50000.5, 151, 50000.5, 0, 0);
      await nudgeMove(450);
      try {
        await waitUntil(
          "arena chunk discovery settle",
          () => {
            const rows = lQuery(
              "SELECT canonical_parent_id FROM life_first_discovery_chunks WHERE player_uuid=? AND chunk_x=3125 AND chunk_z=3125",
              [uuid1]
            );
            return rows.length >= 1 ? rows : null;
          },
          6_000,
          250
        );
      } catch {
        ctx.note("arena chunk (3125,3125) discovery row not observed during settle; duplicate baseline taken after settle sleep");
      }
      await ctx.sleep(1_000);
      const dupBaseParents = actionParentCount("explore_chunk", 6);
      const dupBaseLifePay = lifePayCount();
      const dupBaseXp = jobXpNow(6);
      await tpBot(EXPLORE_DEST.x, EXPLORE_DEST.y, EXPLORE_DEST.z, -90, 0);
      await nudgeMove(450);
      await ctx.sleep(4_000);
      const dupParents = actionParentCount("explore_chunk", 6);
      const dupLifePay = lifePayCount();
      const dupXp = jobXpNow(6);
      if (dupParents !== dupBaseParents || dupLifePay !== dupBaseLifePay || dupXp !== dupBaseXp) {
        throw new Error(
          `explore_chunk duplicate revisit violated: parents ${dupBaseParents}->${dupParents}, ` +
            `LIFE_PAY ${dupBaseLifePay}->${dupLifePay}, job6Xp ${dupBaseXp}->${dupXp} (same chunk re-entry paid again)`
        );
      }
      assertNoFuguLogErrors("explorer chunk");
      return (
        `${formatVerified("first chunk via tp into chunk 3126,3125", verified)}; ` +
        `discoveryRow world=${row.world_uuid} chunk=${row.chunk_x},${row.chunk_z}; ` +
        `revisit unchanged parents=${dupParents} LIFE_PAY=${dupLifePay} job6Xp=${dupXp}`
      );
    }, 180_000);

    await ctx.step("6b. 探検家 ルートチェスト (explore_loot_chest 70C/45XP)", async () => {
      // Always place a plain chest first, then data-merge the LootTable (in that
      // order). Never depend on setblock NBT syntax. This same procedure is the
      // recreateBlock callback below, so retries keep the LootTable instead of
      // overwriting it with a plain chest.
      const setLootChest = async () => {
        const setReply = strip(
          await ctx.rcon.command(
            `execute in minecraft:overworld run setblock ${LOOT_CHEST.x} ${LOOT_CHEST.y} ${LOOT_CHEST.z} minecraft:chest`
          )
        );
        await ctx.sleep(300);
        const mergeReply = strip(
          await ctx.rcon.command(
            `data merge block ${LOOT_CHEST.x} ${LOOT_CHEST.y} ${LOOT_CHEST.z} {LootTable:"minecraft:chests/simple_dungeon"}`
          )
        );
        return `setblock=${setReply} | data merge=${mergeReply}`;
      };
      const setReply = await setLootChest();
      ctx.note(`loot chest setup: ${setReply.slice(0, 300)}`);
      await ctx.sleep(400);
      const data = await blockDataText(LOOT_CHEST);
      if (!/simple_dungeon/.test(data)) {
        throw new Error(
          `loot chest LootTable not confirmed at ${LOOT_CHEST.x},${LOOT_CHEST.y},${LOOT_CHEST.z} after ` +
            `setblock -> data merge sequence (setup=${setReply.slice(0, 300)} data=${data.slice(0, 300)})`
        );
      }
      ctx.note(`loot chest confirmed: ${data.slice(0, 200)}`);
      const baseline = captureBaseline("explore_loot_chest", 6);
      try {
        await openContainerWindow({
          blockPos: LOOT_CHEST,
          standPos: { x: 50017.5, y: 151, z: 50000.5 },
          expectedNames: ["chest"],
          topSize: 27,
          label: "loot chest",
          recreateBlock: setLootChest,
        });
        await ctx.sleep(1_200);
      } finally {
        closeBotWindow();
      }
      await ctx.sleep(400);
      const verified = await verifyActionReward({
        label: "explorer loot chest",
        actionKey: "explore_loot_chest",
        jobId: 6,
        canonicalGross: 7000,
        canonicalXp: 45,
        canonicalRune: 13,
        withRune: true,
        baseline,
      });
      await waitLifeXpGain("explorer loot chest", baseline.lifeXpValues, verified.expectedRune);
      assertNoFuguLogErrors("explorer loot chest");
      return formatVerified("loot chest opened via activateBlock (simple_dungeon)", verified);
    }, 180_000);

    await ctx.step("6c. 探検家 ブラシ (explore_brush 30C/20XP)", async () => {
      await ctx.rcon.command(
        `execute in minecraft:overworld run setblock ${BRUSH_POS.x} ${BRUSH_POS.y} ${BRUSH_POS.z} minecraft:suspicious_sand`
      );
      await ctx.sleep(400);
      const baseline = captureBaseline("explore_brush", 6);
      await tpBot(50019.5, 151, 50002.5, -90, 0);
      await giveAndWait("brush", 1);
      await equipByName("brush", { requireHeld: true });
      const brushResult = await tryBrushUntilSand();
      ctx.note(`brush block transformed after ${brushResult.sends} sends (activate=${brushResult.activateSends} raw=${brushResult.rawSends}) attempts=${brushResult.attempts} waitedMs=${brushResult.waitedMs}; waiting for explore_brush DB reward`);
      const verified = await verifyActionReward({
        label: "explorer brush",
        actionKey: "explore_brush",
        jobId: 6,
        canonicalGross: 3000,
        canonicalXp: 20,
        canonicalRune: 6,
        withRune: true,
        baseline,
        timeoutMs: 30_000,
      });
      await waitLifeXpGain("explorer brush", baseline.lifeXpValues, verified.expectedRune);
      assertNoFuguLogErrors("explorer brush");
      return formatVerified(`suspicious_sand brushed to sand after ${brushResult.sends} sends (activate=${brushResult.activateSends} raw=${brushResult.rawSends}) attempts=${brushResult.attempts} waitedMs=${brushResult.waitedMs}`, verified);
    }, 180_000);

    await ctx.step("7. 総括 (全 outbox CONFIRMED・treasury_minor=0・致命的ログエラーなし)", async () => {
      const rows = await waitUntil("all outbox rows CONFIRMED", () => {
        const r = lQuery(
          "SELECT business_id, payout_kind, status, gross_minor, net_minor, tax_delta_minor, " +
            "treasury_minor, burn_minor FROM life_payout_outbox WHERE player_uuid=? ORDER BY business_id",
          [uuid1]
        );
        if (r.length === 0) throw new Error("no outbox rows for player");
        if (!r.every((row) => row.status === "CONFIRMED")) {
          throw new Error("outbox statuses=" + r.map((row) => `${row.payout_kind}:${row.status}`).join(","));
        }
        return r;
      }, 30_000, 500);

      const treasuryRows = rows.filter((r) => Number(r.treasury_minor) !== 0);
      if (treasuryRows.length > 0) {
        throw new Error(
          `treasury_minor<>0 rows=${treasuryRows.length} (normal run must not fire the treasury leg): ` +
            treasuryRows.map((r) => `${r.payout_kind}:${r.treasury_minor}`).join(",")
        );
      }
      const taxCount = scalar(
        "SELECT COUNT(*) AS c FROM life_payout_outbox WHERE player_uuid=? AND treasury_minor <> 0",
        [uuid1]
      );
      if (taxCount !== 0) throw new Error(`outbox treasury_minor<>0 count=${taxCount} expected=0`);
      const unconfirmed = scalar(
        "SELECT COUNT(*) AS c FROM life_payout_outbox WHERE player_uuid=? AND status <> 'CONFIRMED'",
        [uuid1]
      );
      if (unconfirmed !== 0) throw new Error(`outbox non-CONFIRMED count=${unconfirmed} expected=0`);
      assertNoFuguLogErrors("final summary");
      const byKind = {};
      for (const r of rows) byKind[r.payout_kind] = (byKind[r.payout_kind] || 0) + 1;
      // NOTE: Core-ledger probing (fugu_life_tax_treasury postings) is intentionally not
      // done here — same as Slice 2B; gateway non-call on treasury==0 is unit-tested.
      return (
        `outbox rows=${rows.length} byKind=${JSON.stringify(byKind)} all CONFIRMED, treasury_minor=0 on every row ` +
        `(net leg only; fugu_life_tax_treasury non-call covered by unit tests), no FuguLife/FuguCombat log errors`
      );
    }, 90_000);
  } finally {
    try {
      if (bot1 && bot1.currentWindow) bot1.closeWindow(bot1.currentWindow);
    } catch {
      // ignore
    }
    // Best-effort arena/entity cleanup (outer restore is authoritative; this keeps a
    // reused server tidy between the two consecutive live runs). Never throws.
    try {
      await killTagged(TAG_COW);
      await killTagged(TAG_SHEEP);
      await killTagged(TAG_BREED);
      await ctx.rcon.command(`forceload remove ${ARENA_FILL.x0} ${ARENA_FILL.z0} ${ARENA_FILL.x1} ${ARENA_FILL.z1}`);
      await ctx.rcon.command(
        `fill ${ARENA_FILL.x0} 151 ${ARENA_FILL.z0} ${ARENA_FILL.x1} 156 ${ARENA_FILL.z1} minecraft:air`
      );
    } catch {
      // ignore cleanup failures; quit/disconnect below is the backstop
    }
    try {
      if (bot1) bot1.quit("done");
    } catch {
      // ignore
    }
    try {
      if (typeof ctx.bots?.disconnect === "function") await ctx.bots.disconnect();
    } catch {
      // ignore
    }
  }
}
