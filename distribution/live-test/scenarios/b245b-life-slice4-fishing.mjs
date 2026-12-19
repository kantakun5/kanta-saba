// B-245b Slice 4: Fugu Life 2-Bot live verification for the FuguFishing SPI
// connection (FuguLife registers LifeSkillService; FuguFishing records custom
// catches by rarity, dedicated-priority over the vanilla catch, fresh-fish
// sell bonus by ANGLER level, and the fish_sell_audit trail).
// verification-fixture=false; no Slice 1/2A/2B/3 regression flow is repeated
// here — b245b-life-slice3.mjs stays the baseline for the vanilla jobs.
//
// Steps:
// 1. Plugins enabled (FuguLife / FuguFishing / FuguCombat / FuguEnchantBridge /
//    FuguRpg), bots join, startup logs contain "Wave 2 Slice 4" +
//    "LifeSkillService" (FuguLife) and "lifeSpi=" (FuguFishing),
//    plugins/FuguLife/config.yml already exists with verification-fixture:
//    false (this scenario swaps ONLY plugins/FuguCore/config.yml; the plugin
//    generates its FuguLife config by default and no explorer reward is used),
//    life.db job tables + 7 job rows, fishing.db tables incl. fish_sell_audit
//    (schema v2), arena prep like Slice 3, fishing baselines recorded.
//    Two consecutive runs precondition: between run 1 and run 2 the slot must
//    be fully restored to its pre-run state, including life.db and
//    fishing.db (same outer procedure as Slice 3).
// 2. Sealed tank (Slice 3 proven shape) + real casts (lookAt -> single
//    activateItem -> bobber in water -> bite -> reel -> inventory increase,
//    next aim on failure, max 6 casts). `/fish admin catch` is deliberately
//    NOT used as a substitute: it carries no castId, so it can never produce
//    a Life reward. The catch must land as a FuguFishing custom fish
//    (fish_dex caught_count grows) and record exactly one new
//    fish_species_<rarity> parent (job=2, count=1, ACTIVE,
//    canonical fishing:cast:v1:1:36/<castUuid>) with COIN_PAYOUT/JOB_XP
//    claims, no RUNE_XP reservation/claim, a CONFIRMED LIFE_PAY of the rarity
//    table value (reservations are authoritative when main_bps/lv differ),
//    treasury_minor=0, and the rarity XP credited to life_job_progress job=2.
//    QUEST_PROGRESS is asserted only when an ACTIVE ANGLER quest exists at
//    baseline. Dedicated priority: no new fish_vanilla_catch parent for the
//    same cast, and the canonical parent holds exactly one row.
//    Note: for RARE+ the catch may first start the pull minigame; a timeout
//    still delivers the fish (normal size), so the post-reel inventory poll
//    is widened to 12s (minigame default duration is 6s).
// 3. Fresh-fish sell bonus + audit: reset the daily sell counter, read the
//    Core balance via bot chat (`/fugu balance`, b184 proven helper with the
//    11s command gap) and the pre-sell ANGLER level, compute the expected
//    bonusBps, then `/fish sell all` by bot1 chat. The newest fish_sell_audit
//    row must be SOLD/BULK with that bonusBps, selfCaught=true and
//    catcherUuid == seller on every item, base/bonus/total arithmetic exact,
//    reserved_minor == total_coins * 100, operation_id non-empty;
//    player_daily_sell.sold_minor grows by total_coins * 100, the Core
//    balance grows by total_coins, and the sold fish leaves the inventory.
//    (FuguFishing never cancels the vanilla loot, so a co-delivered vanilla
//    fish may remain in inventory; the inventory check therefore asserts the
//    fish-material count drops by exactly the sold count.)
// 4. Summary: every LIFE_PAY/LIFE_QUEST outbox row for bot1 is CONFIRMED
//    with treasury_minor=0, the Step 2 LIFE_PAY included, and no
//    FuguLife/FuguFishing/FuguCombat log errors (the harness-wide scan in
//    run.mjs additionally enforces fuguOrViaErrorCount=0, allowing only the
//    FuguProposalBridge DEVELOPMENT-secret warning).
// No file deletion or config writes here; the outer procedure / commander
// owns the full slot restore (life.db + fishing.db included) between runs.

import { spawnSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";

// 13 min: join/arena prep, up to 6 real casts (<=60s bite wait each, typical
// lure-3 bite is seconds), catch DB waits, sell chat round-trips (b184 11s
// command gap x3) and the final outbox wait must fit in the worst case.
export const budgetMs = 13 * 60 * 1000;

export const configSwaps = [
  { target: "plugins/FuguCore/config.yml", overlay: "overlays/b245b-life-slice4.yml" },
];

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const ARENA_X = 50000;
const ARENA_Y = 151;
const ARENA_Z = 50000;
const BOT2_WAIT = { x: 49995.5, y: 151, z: 50005.5 };
const ARENA_FILL = { x0: 49990, z0: 49990, x1: 50031, z1: 50010 };
const COMMAND_GAP_MS = 11_000; // b184 proven bot-chat command spacing
const JOB_ANGLER = 2;
// xp = non-main Lv1 gained XP (base tier XP 18/38/82/150/220 halved under B-284);
// minor (coin) is unchanged. No RUNE_XP branch exists for custom catches.
const RARITY_TABLE = {
  fish_species_common: { minor: 1200, xp: 9 },
  fish_species_uncommon: { minor: 2500, xp: 19 },
  fish_species_rare: { minor: 5500, xp: 41 },
  fish_species_epic: { minor: 10000, xp: 75 },
  fish_species_legendary: { minor: 18000, xp: 110 },
};
const FISHING_KEYS = Object.keys(RARITY_TABLE);
const FISH_MATERIALS = ["cod", "salmon", "tropical_fish", "pufferfish"];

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
  const py = path.join(os.tmpdir(), `fugu-b245s4-sql-${process.pid}.py`);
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

// FishingDatabase.dayKey: Asia/Tokyo date, before 02:00 JST counts as the
// previous day.
function jstDayKey(date = new Date()) {
  const parts = new Intl.DateTimeFormat("en-US", {
    timeZone: "Asia/Tokyo",
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
    hour: "2-digit",
    hourCycle: "h23",
  }).formatToParts(date);
  const get = (t) => {
    const p = parts.find((x) => x.type === t);
    return p ? Number(p.value) : NaN;
  };
  let y = get("year");
  let mo = get("month");
  let d = get("day");
  const h = get("hour");
  if (h < 2) {
    const prev = new Date(Date.UTC(y, mo - 1, d) - 24 * 60 * 60 * 1000);
    y = prev.getUTCFullYear();
    mo = prev.getUTCMonth() + 1;
    d = prev.getUTCDate();
  }
  const pad = (n) => String(n).padStart(2, "0");
  return `${y}-${pad(mo)}-${pad(d)}`;
}

// FishingSellBonus.sellBonusBps: 500 + (1500 * (clamp(lv,1,100)-1)) / 99.
function expectedSellBonusBps(level) {
  const clamped = Math.max(1, Math.min(100, Number(level) || 1));
  return 500 + Math.floor((1500 * (clamped - 1)) / 99);
}

function parseBalance(text) {
  const match = strip(text).match(/残高=([0-9]+(?:\.[0-9]+)?)/);
  if (!match) throw new Error(`no balance in: ${strip(text)}`);
  return Number(match[1]);
}

export async function run(ctx) {
  const serverHome = process.env.FUGU_SERVER;
  assertVerify(serverHome);
  const lifeDb = path.join(serverHome, "plugins", "FuguLife", "life.db");
  const fishingDb = path.join(serverHome, "plugins", "FuguFishing", "fishing.db");
  const lifeConfig = path.join(serverHome, "plugins", "FuguLife", "config.yml");
  const combatPlayersYml = path.join(serverHome, "plugins", "FuguCombat", "players.yml");
  let bot1 = null;
  let bot2 = null;
  const lastCmd = new Map();

  function lQuery(sql, params = []) {
    return sqlJson(lifeDb, sql, params);
  }

  function fQuery(sql, params = []) {
    return sqlJson(fishingDb, sql, params);
  }

  function scalar(rows) {
    const row = rows && rows[0];
    if (!row) return null;
    const value = row.c ?? Object.values(row)[0];
    return value === undefined || value === null ? null : Number(value);
  }

  function lScalar(sql, params = []) {
    return scalar(lQuery(sql, params));
  }

  function fScalar(sql, params = []) {
    return scalar(fQuery(sql, params));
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

  function fuguLogErrors() {
    const scan = ctx.log.scanErrors();
    return scan.lines.filter((line) =>
      /FuguLife|FuguFishing|FuguCombat|dev\.fugu\.(life|fishing)/.test(line.text)
    );
  }

  function assertNoFuguLogErrors(where) {
    const hits = fuguLogErrors();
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

  let uuid1 = botUuid(BOT1);

  function vec3(bot, x, y, z) {
    const Position = bot.entity.position.constructor;
    return new Position(x, y, z);
  }

  // ---- bot chat helpers (b184 proven: /fugu balance + command response wait) ----

  async function pause(bot) {
    const at = (lastCmd.get(bot.username) || 0) + COMMAND_GAP_MS;
    const wait = at - Date.now();
    if (wait > 0) await ctx.sleep(wait);
    lastCmd.set(bot.username, Date.now());
  }

  async function balance(bot) {
    await pause(bot);
    const wait = ctx.bots.waitMessage(bot, (line) => strip(line).includes("残高="), 20_000);
    bot.chat("/fugu balance");
    return parseBalance(await wait);
  }

  async function command(bot, text, matcher, timeoutMs = 25_000) {
    await pause(bot);
    const wait = ctx.bots.waitMessage(bot, (line) => matcher(strip(line)), timeoutMs);
    bot.chat(text);
    return strip(await wait);
  }

  // ---- bot action helpers (Slice 3 proven shapes) ----

  async function tpBot(x, y, z, yaw = 0, pitch = 0) {
    await ctx.rcon.command(`tp ${BOT1} ${x} ${y} ${z} ${yaw} ${pitch}`);
    await ctx.sleep(500);
  }

  function countInv(name) {
    return bot1.inventory
      .items()
      .filter((it) => it.name === name)
      .reduce((sum, it) => sum + it.count, 0);
  }

  function countFishItems(bot) {
    return bot.inventory
      .items()
      .filter((i) => FISH_MATERIALS.includes(i.name))
      .reduce((s, i) => s + i.count, 0);
  }

  function invFishByName(bot) {
    const out = {};
    for (const name of FISH_MATERIALS) {
      const n = bot.inventory
        .items()
        .filter((i) => i.name === name)
        .reduce((s, i) => s + i.count, 0);
      if (n > 0) out[name] = n;
    }
    return out;
  }

  function invDump() {
    return bot1.inventory
      .items()
      .map((it) => `${it.name}x${it.count}`)
      .join(",");
  }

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

  function lifeXpValues() {
    if (!fs.existsSync(combatPlayersYml)) return [];
    const yml = fs.readFileSync(combatPlayersYml, "utf8");
    return [...yml.matchAll(/life-xp:\s*(\d+)/g)].map((m) => Number(m[1]));
  }

  // Notes the players.yml delta for listener-covered actions (LifeRuneListener
  // also reacts to fishing). Deliberately not asserted: the strict check is
  // the DB-side absence of a RUNE_XP reservation/claim on the custom parent.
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
        `(LifeRuneListener separate grant possible; Life RUNE_XP branch absence is verified in life.db)`
    );
    return delta;
  }

  // Real fishing, Slice 3 proven route: cast (activateItem) -> bobber settles
  // in water -> bite (y-drop / velocity) -> reel (activateItem) -> inventory
  // must actually grow before the cast counts; otherwise re-cast with the next
  // aim (max 6 casts, each within 60s). Slice 4 widening: the post-reel poll
  // runs 12s instead of Slice 3's 4s because a RARE+ custom catch may first
  // start the pull minigame and only deliver on completion/timeout (default
  // duration 6s; a timeout still delivers the fish at normal size).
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
        // Bite != catch: only an actual inventory increase counts, as in
        // Slice 3/b248. The poll is widened to 12s for the Slice 4 pull
        // minigame (RARE+ delivers on completion/timeout, default 6s).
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
            12_000,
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

  // ---- life.db helpers (Slice 3 patterns) ----

  function jobXpNow(jobId) {
    return lScalar("SELECT total_xp AS c FROM life_job_progress WHERE player_uuid=? AND job_id=?", [uuid1, jobId]);
  }

  function jobLevelNow(jobId) {
    return lScalar("SELECT level AS c FROM life_job_progress WHERE player_uuid=? AND job_id=?", [uuid1, jobId]);
  }

  function latestQuestDayKey() {
    const row = lQuery(
      "SELECT day_key FROM life_daily_quest_sets WHERE player_uuid=? ORDER BY day_key DESC LIMIT 1",
      [uuid1]
    )[0];
    return row && row.day_key != null ? String(row.day_key) : null;
  }

  // Baseline before the real cast: every fishing parent id (5 rarity keys +
  // vanilla), LIFE_PAY ids, ANGLER xp, today's ACTIVE ANGLER quest (if any),
  // fish_dex caught_count sum, and the players.yml life-xp snapshot.
  function captureFishingBaseline() {
    const jobXp = jobXpNow(JOB_ANGLER);
    if (jobXp === null) throw new Error("job 2 (ANGLER) progress missing at catch baseline");
    const keys = [...FISHING_KEYS, "fish_vanilla_catch"];
    const placeholders = keys.map(() => "?").join(",");
    const parents = lQuery(
      `SELECT canonical_parent_id, action_key FROM life_activity_parents WHERE player_uuid=? AND action_key IN (${placeholders})`,
      [uuid1, ...keys]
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
          [uuid1, questDayKey, JOB_ANGLER]
        )
      : [];
    const dexCaughtSum = fScalar(
      "SELECT COALESCE(SUM(caught_count),0) AS c FROM fish_dex WHERE player_uuid=?",
      [uuid1]
    );
    return {
      parentIds: new Set(parents.map((r) => r.canonical_parent_id)),
      vanillaParentIds: new Set(
        parents.filter((r) => r.action_key === "fish_vanilla_catch").map((r) => r.canonical_parent_id)
      ),
      lifePayIds: new Set(pays.map((r) => r.business_id)),
      jobXp,
      questDayKey,
      quest: quests.length > 0 ? quests[0] : null,
      dexCaughtSum: dexCaughtSum === null ? 0 : dexCaughtSum,
      lifeXpValues: lifeXpValues(),
    };
  }

  function newSpeciesParents(baseline) {
    const placeholders = FISHING_KEYS.map(() => "?").join(",");
    return lQuery(
      "SELECT canonical_parent_id, source_id, operation_id, job_id, action_key, count, main_bps, lv_start, parent_status " +
        `FROM life_activity_parents WHERE player_uuid=? AND job_id=? AND action_key IN (${placeholders})`,
      [uuid1, JOB_ANGLER, ...FISHING_KEYS]
    ).filter((r) => !baseline.parentIds.has(r.canonical_parent_id));
  }

  function vanillaParentCount() {
    return lScalar(
      "SELECT COUNT(*) AS c FROM life_activity_parents WHERE player_uuid=? AND action_key='fish_vanilla_catch' AND job_id=?",
      [uuid1, JOB_ANGLER]
    );
  }

  // Waits for the single new fish_species_<rarity> parent and strictly checks
  // reservations, claims, the LIFE_PAY outbox row, cumulative ANGLER XP and
  // (when an ACTIVE quest existed at baseline) quest progress. Canonical
  // table values are asserted strictly at main_bps=10000/lv_start=1; otherwise
  // the reservations are authoritative and must agree with outbox + XP delta.
  async function verifyCustomCatchReward(baseline, timeoutMs = 30_000) {
    return await waitUntil(
      "custom catch activity rewards",
      () => {
        const parents = newSpeciesParents(baseline);
        if (parents.length !== 1) throw new Error(`new fish_species_* parents=${parents.length} expected=1`);
        const parent = parents[0];
        const table = RARITY_TABLE[parent.action_key];
        if (!table) throw new Error(`unexpected custom catch action_key=${parent.action_key}`);
        if (String(parent.source_id) !== "fugu_fishing") {
          throw new Error(`custom catch source_id=${parent.source_id} expected=fugu_fishing`);
        }
        if (Number(parent.job_id) !== JOB_ANGLER) {
          throw new Error(`custom catch job_id=${parent.job_id} expected=${JOB_ANGLER}`);
        }
        if (Number(parent.count) !== 1) {
          throw new Error(`custom catch parent count=${parent.count} expected=1`);
        }
        if (String(parent.parent_status) !== "ACTIVE") {
          throw new Error(`custom catch parent_status=${parent.parent_status} expected=ACTIVE`);
        }
        if (!/^fishing:cast:v1:1:36\/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(String(parent.canonical_parent_id))) {
          throw new Error(`custom catch canonical_parent_id malformed: ${parent.canonical_parent_id}`);
        }
        const reservations = Object.fromEntries(
          lQuery(
            "SELECT reward_branch, reserved_payout_minor, reserved_gained_xp, reserved_rune_xp " +
              "FROM life_activity_branch_reservations WHERE canonical_parent_id=?",
            [parent.canonical_parent_id]
          ).map((r) => [r.reward_branch, r])
        );
        if (reservations.RUNE_XP) {
          throw new Error(
            `custom catch must have no RUNE_XP reservation but found reserved_rune_xp=${reservations.RUNE_XP.reserved_rune_xp}`
          );
        }
        const expectedGross = reservations.COIN_PAYOUT
          ? Number(reservations.COIN_PAYOUT.reserved_payout_minor)
          : table.minor;
        const expectedXp = reservations.JOB_XP
          ? Number(reservations.JOB_XP.reserved_gained_xp)
          : table.xp;
        const canonicalApplied = Number(parent.main_bps) === 10000 && Number(parent.lv_start) === 1;
        if (canonicalApplied) {
          if (expectedGross !== table.minor || expectedXp !== table.xp) {
            throw new Error(
              `non-main Lv1 ${parent.action_key} reservations gross=${expectedGross} xp=${expectedXp} ` +
                `expected ${table.minor}/${table.xp}`
            );
          }
        } else if (expectedGross <= 0 || expectedXp <= 0) {
          throw new Error(
            `${parent.action_key} reservations gross=${expectedGross} xp=${expectedXp} must be >0 (main_bps=${parent.main_bps} lv=${parent.lv_start})`
          );
        }
        const claims = lQuery(
          "SELECT reward_branch FROM life_activity_branch_claims WHERE canonical_parent_id=?",
          [parent.canonical_parent_id]
        ).map((r) => r.reward_branch);
        for (const branch of ["COIN_PAYOUT", "JOB_XP"]) {
          if (!claims.includes(branch)) throw new Error(`${parent.action_key} claims=${claims.join(",")} missing ${branch}`);
        }
        if (claims.includes("RUNE_XP")) {
          throw new Error(`${parent.action_key} claims=${claims.join(",")} must not contain RUNE_XP`);
        }
        if (baseline.quest && !claims.includes("QUEST_PROGRESS")) {
          throw new Error(
            `${parent.action_key} claims=${claims.join(",")} missing QUEST_PROGRESS (ACTIVE ANGLER quest slot=${baseline.quest.slot} at baseline)`
          );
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
        if (outbox.length !== 1) throw new Error(`${parent.action_key} LIFE_PAY rows=${outbox.length} expected=1`);
        const row = outbox[0];
        if (row.status !== "CONFIRMED") throw new Error(`${parent.action_key} outbox status=${row.status}`);
        if (
          Number(row.gross_minor) !== expectedGross ||
          Number(row.net_minor) !== expectedGross ||
          Number(row.treasury_minor) !== 0 ||
          Number(row.burn_minor) !== 0
        ) {
          throw new Error(
            `${parent.action_key} outbox gross=${row.gross_minor} net=${row.net_minor} expected=${expectedGross} ` +
              `treasury=${row.treasury_minor} burn=${row.burn_minor}`
          );
        }
        const jobXp = jobXpNow(JOB_ANGLER);
        if (jobXp !== baseline.jobXp + expectedXp) {
          throw new Error(`ANGLER total_xp=${jobXp} expected=${baseline.jobXp}+${expectedXp}`);
        }
        let questNow = null;
        if (baseline.quest) {
          const questDayKey = baseline.questDayKey || baseline.quest.day_key || null;
          if (!questDayKey) {
            throw new Error(`${parent.action_key} baseline quest slot=${baseline.quest.slot} has no day_key to bind`);
          }
          questNow = lQuery(
            "SELECT day_key, slot, progress, status, goal FROM life_daily_quests " +
              "WHERE player_uuid=? AND day_key=? AND slot=?",
            [uuid1, questDayKey, baseline.quest.slot]
          )[0];
          if (!questNow) throw new Error(`${parent.action_key} quest slot=${baseline.quest.slot} disappeared`);
          const prog = Number(questNow.progress);
          const baseProg = Number(baseline.quest.progress);
          const goal = Number(questNow.goal);
          if (!(prog > baseProg && prog <= goal)) {
            throw new Error(
              `${parent.action_key} quest progress=${prog} expected >${baseProg} and <=goal=${goal} (status=${questNow.status})`
            );
          }
        }
        return { parent, claims, row, expectedGross, expectedXp, jobXpNow: jobXp, questNow, canonicalApplied, table };
      },
      timeoutMs,
      500
    );
  }

  try {
    await ctx.step("1. プラグイン有効・ボット参加・fixture=false・起動ログ・life/fishing DB・水槽アリーナ準備", async () => {
      const pluginsOut = strip(await ctx.rcon.command("plugins"));
      for (const name of ["FuguLife", "FuguFishing", "FuguCombat", "FuguEnchantBridge", "FuguRpg"]) {
        if (!pluginsOut.includes(name)) {
          throw new Error(`expected plugin ${name} enabled in plugins output: ${pluginsOut.slice(0, 600)}`);
        }
      }
      const logText = ctx.log.textSince(0);
      for (const pattern of [
        /Error occurred while enabling FuguLife/,
        /Error occurred while enabling FuguFishing/,
        /Error occurred while enabling FuguCombat/,
        /FuguLife の DB を開けませんでした/,
      ]) {
        if (pattern.test(logText)) throw new Error(`startup failure found: ${pattern}`);
      }
      if (!/Wave 2 Slice 4/.test(logText)) {
        throw new Error("FuguLife startup log does not contain 'Wave 2 Slice 4' (Slice 4 wiring not enabled?)");
      }
      if (!/LifeSkillService/.test(logText)) {
        throw new Error("FuguLife startup log does not mention LifeSkillService registration (Slice 4 SPI wiring missing?)");
      }
      const spiMatch = logText.match(/lifeSpi=(true|false)/);
      if (!spiMatch) {
        throw new Error("FuguFishing startup log does not contain 'lifeSpi=' (Slice 4 bridge wiring missing?)");
      }
      // lifeSpi is sampled at FuguFishing enable time; the bridge re-resolves
      // the provider on every use, so Step 2's recorded parent is the
      // decisive functional proof either way. A false here is noted, the
      // missing marker above is a hard fail.
      ctx.note(
        spiMatch[1] === "true"
          ? "FuguFishing startup log: lifeSpi=true (LifeSkillService provider connected at enable)"
          : "FuguFishing startup log: lifeSpi=false at enable time (provider resolved per-use; Step 2 parent record is the decisive proof)"
      );
      if (!fs.existsSync(lifeConfig)) {
        throw new Error(
          `missing config: ${lifeConfig} (plugins/FuguLife/config.yml must already exist in the slot; ` +
            `the plugin generates it by default, this scenario performs no FuguLife config swap)`
        );
      }
      const cfg = fs.readFileSync(lifeConfig, "utf8");
      if (!/verification-fixture:\s*false/.test(cfg)) {
        throw new Error("FuguLife/config.yml must keep verification-fixture: false");
      }
      ctx.note("FuguLife/config.yml present with verification-fixture: false (no FuguLife config swap in this scenario)");

      await ctx.rcon.command("difficulty peaceful");
      await ctx.sleep(400);
      bot1 = await ctx.bots.join(BOT1, 90_000);
      const playerUuid = (bot1.player && bot1.player.uuid) || bot1.uuid;
      if (playerUuid) uuid1 = String(playerUuid).toLowerCase();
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
        `tp ${BOT2} ${BOT2_WAIT.x} ${BOT2_WAIT.y} ${BOT2_WAIT.z} 0 0`,
      ]) {
        const reply = strip(await ctx.rcon.command(cmd));
        if (!/Teleported/i.test(cmd) && /not loaded|error|invalid|unknown|failed/i.test(reply)) {
          throw new Error(`arena prep command failed: ${cmd} -> ${reply.slice(0, 160)}`);
        }
      }
      await ctx.rcon.command(`effect give ${BOT1} resistance 300 4 true`);
      await ctx.rcon.command(`effect give ${BOT2} resistance 300 4 true`);

      await waitUntil("life.db basic tables + job rows + fishing.db tables", () => {
        if (!fs.existsSync(lifeDb)) throw new Error("life.db not created");
        if (!fs.existsSync(fishingDb)) throw new Error("fishing.db not created");
        const lifeTables = new Set(
          lQuery("SELECT name FROM sqlite_master WHERE type='table'").map((r) => r.name)
        );
        for (const req of ["life_activity_parents", "life_activity_branch_reservations", "life_activity_branch_claims", "life_payout_outbox", "life_job_progress", "life_daily_quests"]) {
          if (!lifeTables.has(req)) throw new Error(`life.db missing table ${req}`);
        }
        const jobs = lScalar("SELECT COUNT(*) AS c FROM life_job_progress WHERE player_uuid=?", [uuid1]);
        if (jobs !== 7) throw new Error(`jobs=${jobs} expected=7`);
        const uv = scalar(fQuery("PRAGMA user_version"));
        if (uv === null || uv < 2) throw new Error(`fishing.db user_version=${uv} expected>=2 (v2 migration)`);
        const fishTables = new Set(
          fQuery("SELECT name FROM sqlite_master WHERE type='table'").map((r) => r.name)
        );
        for (const req of ["schema_meta", "fish_dex", "world_records", "player_daily_sell", "fish_sell_audit"]) {
          if (!fishTables.has(req)) throw new Error(`fishing.db missing table ${req}`);
        }
        return true;
      }, 25_000, 500);

      const anglerLevel = jobLevelNow(JOB_ANGLER);
      const auditTotal = fScalar("SELECT COUNT(*) AS c FROM fish_sell_audit");
      const auditBot1 = fScalar("SELECT COUNT(*) AS c FROM fish_sell_audit WHERE player_uuid=?", [uuid1]);
      const dexRows = fScalar("SELECT COUNT(*) AS c FROM fish_dex WHERE player_uuid=?", [uuid1]);
      const dexSum = fScalar("SELECT COALESCE(SUM(caught_count),0) AS c FROM fish_dex WHERE player_uuid=?", [uuid1]);
      const todayKey = jstDayKey();
      const dailyToday = fScalar(
        "SELECT sold_minor AS c FROM player_daily_sell WHERE player_uuid=? AND day_key=?",
        [uuid1, todayKey]
      );
      ctx.note(
        `bot1 pos=${JSON.stringify(bot1.entity.position)} mode=${bot1.game.gameMode} ` +
          `ANGLER level=${anglerLevel} (fresh DB=1) fish_sell_audit total=${auditTotal} bot1=${auditBot1} ` +
          `fish_dex rows=${dexRows} caughtSum=${dexSum} player_daily_sell[${todayKey}]=${dailyToday === null ? "null" : dailyToday}`
      );
      assertNoFuguLogErrors("startup");
      return (
        `plugins ok (FuguFishing lifeSpi=${spiMatch[1]}), joined ${BOT1}/${BOT2}, fixture=false, ` +
        `Slice 4 startup logs, life.db tables+jobs=7, fishing.db v2+fish_sell_audit, arena at ${ARENA_X},${ARENA_Y},${ARENA_Z}`
      );
    }, 180_000);

    await ctx.step("2. 密閉水槽・実釣り→カスタム釣獲報酬＋専用優先 (fish_species_<rarity>)", async () => {
      // Sealed tank, Slice 3 proven shape: stone perimeter walls
      // (x=50005/50013, z=50004/50011, y=151..152), water x=50006..50012 /
      // z=50005..50010 y=151..152, centre pillar (50008, 50007) stone
      // y=151..152; bot1 stands on the pillar top at y=153.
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
      const baseline = captureFishingBaseline();
      const vanillaBefore = vanillaParentCount();
      await tpBot(50008.5, 153, 50007.5, -90, 30);
      await ctx.rcon.command(`effect give ${BOT1} resistance 300 4 true`);
      // Real cast only: /fish admin catch has no castId and is never a
      // Life-reward substitute.
      const fishResult = await fishOneCatch();
      ctx.note(
        `real catch path completed: cast=${fishResult.cast} bite=${fishResult.biteTrigger} caught=${fishResult.caught} inv=[${invDump()}]`
      );
      // FuguFishing custom delivery evidence first: fish_dex caught_count
      // sum grows (deliverCaughtFish records the dex):
      // (the caught item itself is a vanilla-material item with fish PDC /
      // custom name, so material alone does not prove the custom path).
      await waitUntil(
        "custom catch evidence (fish_dex growth or species parent)",
        () => {
          const sum = fScalar("SELECT COALESCE(SUM(caught_count),0) AS c FROM fish_dex WHERE player_uuid=?", [uuid1]);
          if (sum !== null && sum > baseline.dexCaughtSum) return true;
          if (newSpeciesParents(baseline).length >= 1) return true;
          throw new Error(
            `fish_dex caughtSum=${sum} baseline=${baseline.dexCaughtSum} speciesParents=${newSpeciesParents(baseline).length} inv=[${invDump()}]`
          );
        },
        20_000,
        500
      );
      const verified = await verifyCustomCatchReward(baseline, 30_000);
      await noteListenerLifeXpDelta("custom catch", baseline.lifeXpValues);
      // Dedicated priority: the same cast must not also record the vanilla
      // reward, and the canonical cast parent must hold exactly one row.
      await ctx.sleep(2_000); // settle window for any wrongful async vanilla record
      const vanillaAfter = vanillaParentCount();
      if (vanillaBefore === null || vanillaAfter === null) {
        throw new Error(`vanilla parent count unreadable before=${vanillaBefore} after=${vanillaAfter}`);
      }
      if (vanillaAfter !== vanillaBefore) {
        throw new Error(
          `dedicated-priority violated: fish_vanilla_catch parents ${vanillaBefore}->${vanillaAfter} for the same cast ` +
            `(expected unchanged; the custom fish_species parent is the only reward)`
        );
      }
      const sameCastRows = lScalar(
        "SELECT COUNT(*) AS c FROM life_activity_parents WHERE player_uuid=? AND canonical_parent_id=?",
        [uuid1, verified.parent.canonical_parent_id]
      );
      if (sameCastRows !== 1) {
        throw new Error(
          `dedicated-priority violated: parents for cast ${verified.parent.canonical_parent_id.slice(0, 40)}... =${sameCastRows} expected=1`
        );
      }
      assertNoFuguLogErrors("custom catch");
      const questPart = verified.questNow
        ? ` quest day=${verified.questNow.day_key ?? "?"} slot=${verified.questNow.slot} progress=${verified.questNow.progress}/${verified.questNow.goal} status=${verified.questNow.status}`
        : ` questBaseline=none (QUEST_PROGRESS claim not required)`;
      return (
        `custom catch via real casts (cast=${fishResult.cast}, bite=${fishResult.biteTrigger}, caughtItem=${fishResult.caught}): ` +
        `parent=${verified.parent.canonical_parent_id.slice(0, 12)}... action=${verified.parent.action_key} job=${verified.parent.job_id} count=${verified.parent.count} ` +
        `status=${verified.parent.parent_status} main_bps=${verified.parent.main_bps} lv=${verified.parent.lv_start} canonical=${verified.canonicalApplied} claims=${verified.claims.join(",")}, ` +
        `LIFE_PAY ${verified.row.business_id} CONFIRMED gross=${verified.row.gross_minor} net=${verified.row.net_minor} treasury=0, ` +
        `ANGLER xp=${verified.jobXpNow} (+${verified.expectedXp}) runeReserved=0, fish_dex caughtSum ${baseline.dexCaughtSum}->${baseline.dexCaughtSum}+1, ` +
        `vanilla parents unchanged=${vanillaAfter}${questPart}`
      );
    }, 360_000);

    await ctx.step("3. 鮮魚目利き売却ボーナス＋売却監査 (fish_sell_audit SOLD)", async () => {
      await ctx.rcon.command(`fish admin resetdaily ${BOT1}`);
      await ctx.sleep(400);
      const balBefore = await balance(bot1);
      const levelBefore = jobLevelNow(JOB_ANGLER);
      if (levelBefore === null) throw new Error("ANGLER level unreadable before sell");
      const expectedBps = expectedSellBonusBps(levelBefore);
      const todayKey = jstDayKey();
      const dailyBefore = fScalar(
        "SELECT sold_minor AS c FROM player_daily_sell WHERE player_uuid=? AND day_key=?",
        [uuid1, todayKey]
      );
      const auditIdsBefore = new Set(
        fQuery("SELECT sale_id FROM fish_sell_audit WHERE player_uuid=?", [uuid1]).map((r) => r.sale_id)
      );
      const fishBefore = countFishItems(bot1);
      const fishByNameBefore = invFishByName(bot1);
      if (fishBefore < 1) {
        throw new Error(
          `no fish-material item in inventory before sell (held=${bot1.heldItem ? bot1.heldItem.name : "none"} inv=[${invDump()}])`
        );
      }
      ctx.note(
        `pre-sell: balance=${balBefore} ANGLER level=${levelBefore} expectedBonusBps=${expectedBps} ` +
          `dailySold[${todayKey}]=${dailyBefore === null ? "null" : dailyBefore} fishItems=${fishBefore} byName=${JSON.stringify(fishByNameBefore)} inv=[${invDump()}]`
      );

      const sellMsg = await command(bot1, "/fish sell all", (t) => t.includes("で売却しました"));
      ctx.note(`sell response: ${sellMsg}`);
      const msgMatch = sellMsg.match(/(\d+)匹の魚を合計\s*([\d,]+)\s*コイン/);
      if (!msgMatch) throw new Error(`sell response does not carry count/total: ${sellMsg}`);
      const soldCountMsg = Number(msgMatch[1]);
      const soldTotalMsg = Number(msgMatch[2].replaceAll(",", ""));
      if (soldCountMsg !== 1) {
        throw new Error(
          `expected exactly 1 custom fish sold (single real catch in Step 2), message count=${soldCountMsg}: ${sellMsg}`
        );
      }

      const audit = await waitUntil(
        "new fish_sell_audit row for bot1",
        () => {
          const rows = fQuery(
            "SELECT sale_id, player_uuid, player_name, day_key, mode, status, total_base_coins, bonus_bps, " +
              "total_bonus_coins, total_coins, reserved_minor, operation_id, error_code, items_json, created_at_ms " +
              "FROM fish_sell_audit WHERE player_uuid=? ORDER BY created_at_ms DESC, sale_id DESC",
            [uuid1]
          ).filter((r) => !auditIdsBefore.has(r.sale_id));
          if (rows.length !== 1) throw new Error(`new audit rows=${rows.length} expected=1`);
          return rows[0];
        },
        20_000,
        500
      );

      if (String(audit.status) !== "SOLD") throw new Error(`audit status=${audit.status} expected=SOLD`);
      if (String(audit.mode) !== "BULK") throw new Error(`audit mode=${audit.mode} expected=BULK (sell all)`);
      if (Number(audit.bonus_bps) !== expectedBps) {
        throw new Error(
          `audit bonus_bps=${audit.bonus_bps} expected=${expectedBps} (ANGLER level=${levelBefore} before sell)`
        );
      }
      const totalBase = Number(audit.total_base_coins);
      const totalBonus = Number(audit.total_bonus_coins);
      const totalCoins = Number(audit.total_coins);
      if (totalBase + totalBonus !== totalCoins) {
        throw new Error(`audit totals mismatch base=${totalBase} bonus=${totalBonus} total=${totalCoins}`);
      }
      if (Number(audit.reserved_minor) !== totalCoins * 100) {
        throw new Error(`audit reserved_minor=${audit.reserved_minor} expected=${totalCoins * 100} (total_coins*100)`);
      }
      if (!audit.operation_id || String(audit.operation_id).trim() === "") {
        throw new Error("audit operation_id is empty after SOLD");
      }
      if (soldTotalMsg !== totalCoins) {
        throw new Error(`sell message total=${soldTotalMsg} != audit total_coins=${totalCoins}`);
      }

      let items;
      try {
        items = JSON.parse(String(audit.items_json));
      } catch (err) {
        throw new Error(`audit items_json is not JSON (${err.message}): ${String(audit.items_json).slice(0, 200)}`);
      }
      if (!Array.isArray(items) || items.length === 0) {
        throw new Error(`audit items_json must be a non-empty array, got: ${String(audit.items_json).slice(0, 200)}`);
      }
      let sumBase = 0;
      let sumBonus = 0;
      let sumTotal = 0;
      let sumAmount = 0;
      for (const item of items) {
        const amount = Number(item.amount);
        const baseUnit = Number(item.baseUnitCoins);
        const bonusUnit = Number(item.bonusUnitCoins);
        const unitSell = Number(item.unitSellCoins);
        if (item.selfCaught !== true) {
          throw new Error(`audit item selfCaught=${item.selfCaught} expected=true (self-caught custom fish): ${JSON.stringify(item)}`);
        }
        if (String(item.catcherUuid).toLowerCase() !== uuid1.toLowerCase()) {
          throw new Error(`audit item catcherUuid=${item.catcherUuid} expected seller=${uuid1}`);
        }
        const expectedBonusUnit = Math.floor((baseUnit * expectedBps) / 10000);
        if (bonusUnit !== expectedBonusUnit) {
          throw new Error(
            `audit item bonusUnitCoins=${bonusUnit} expected floor(${baseUnit}*${expectedBps}/10000)=${expectedBonusUnit}`
          );
        }
        if (unitSell !== baseUnit + bonusUnit) {
          throw new Error(`audit item unitSellCoins=${unitSell} != base+bonus=${baseUnit + bonusUnit}`);
        }
        sumBase += baseUnit * amount;
        sumBonus += bonusUnit * amount;
        sumTotal += unitSell * amount;
        sumAmount += amount;
      }
      if (sumAmount !== soldCountMsg) {
        throw new Error(`audit items amount sum=${sumAmount} != message count=${soldCountMsg}`);
      }
      if (sumBase !== totalBase || sumBonus !== totalBonus || sumTotal !== totalCoins) {
        throw new Error(
          `audit item sums base=${sumBase} bonus=${sumBonus} total=${sumTotal} != header ${totalBase}/${totalBonus}/${totalCoins}`
        );
      }

      const dailyBeforeForAuditDay =
        String(audit.day_key) === todayKey ? (dailyBefore === null ? 0 : dailyBefore) : 0;
      const dailyAfter = await waitUntil(
        "player_daily_sell grows by total_coins*100",
        () => {
          const sold = fScalar(
            "SELECT sold_minor AS c FROM player_daily_sell WHERE player_uuid=? AND day_key=?",
            [uuid1, String(audit.day_key)]
          );
          if (sold === null) throw new Error(`no player_daily_sell row for day=${audit.day_key}`);
          const expected = dailyBeforeForAuditDay + totalCoins * 100;
          if (sold !== expected) {
            throw new Error(`sold_minor=${sold} expected=${dailyBeforeForAuditDay}+${totalCoins * 100}=${expected}`);
          }
          return sold;
        },
        20_000,
        500
      );

      const balAfter = await balance(bot1);
      const deltaMinor = Math.round((balAfter - balBefore) * 100);
      if (deltaMinor !== totalCoins * 100) {
        throw new Error(
          `Core balance delta=${balAfter - balBefore} coins (${deltaMinor} minor) != audit total_coins=${totalCoins} ` +
            `(before=${balBefore} after=${balAfter})`
        );
      }

      await waitUntil(
        "sold custom fish left the inventory",
        () => {
          const now = countFishItems(bot1);
          if (now !== fishBefore - soldCountMsg) {
            throw new Error(
              `fish-material count=${now} expected=${fishBefore - soldCountMsg} (${fishBefore}-${soldCountMsg}) inv=[${invDump()}]`
            );
          }
          return true;
        },
        10_000,
        250
      );

      assertNoFuguLogErrors("fish sell");
      return (
        `sell all OK: message count=${soldCountMsg} total=${soldTotalMsg}C, audit ${String(audit.sale_id).slice(0, 8)} ` +
        `SOLD/BULK bonusBps=${audit.bonus_bps} (Lv${levelBefore}) base=${totalBase} bonus=${totalBonus} total=${totalCoins} ` +
        `reservedMinor=${audit.reserved_minor} op=${String(audit.operation_id).slice(0, 12)}, ` +
        `dailySold[${audit.day_key}]=${dailyAfter}, balance ${balBefore}->${balAfter} (+${totalCoins}C), ` +
        `fishItems ${fishBefore}->${countFishItems(bot1)}`
      );
    }, 180_000);

    await ctx.step("4. 総括 (全 outbox CONFIRMED・treasury_minor=0・致命的ログエラーなし)", async () => {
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
      const lifePayConfirmed = lScalar(
        "SELECT COUNT(*) AS c FROM life_payout_outbox WHERE player_uuid=? AND payout_kind='LIFE_PAY' AND status='CONFIRMED'",
        [uuid1]
      );
      const auditSolds = fScalar(
        "SELECT COUNT(*) AS c FROM fish_sell_audit WHERE player_uuid=? AND status='SOLD'",
        [uuid1]
      );
      if (!lifePayConfirmed || lifePayConfirmed < 1) {
        throw new Error(`no CONFIRMED LIFE_PAY row for the custom catch (count=${lifePayConfirmed})`);
      }
      if (!auditSolds || auditSolds < 1) {
        throw new Error(`no SOLD fish_sell_audit row for bot1 (count=${auditSolds})`);
      }
      assertNoFuguLogErrors("final summary");
      const byKind = {};
      for (const r of rows) byKind[r.payout_kind] = (byKind[r.payout_kind] || 0) + 1;
      return (
        `outbox rows=${rows.length} byKind=${JSON.stringify(byKind)} all CONFIRMED, treasury_minor=0 on every row ` +
        `(net leg only; fugu_life_tax_treasury non-call covered by unit tests), LIFE_PAY CONFIRMED=${lifePayConfirmed}, ` +
        `fish_sell_audit SOLD=${auditSolds}, no FuguLife/FuguFishing/FuguCombat log errors`
      );
    }, 90_000);
  } finally {
    try {
      if (bot1 && bot1.currentWindow) bot1.closeWindow(bot1.currentWindow);
    } catch {
      // ignore
    }
    // Best-effort arena cleanup (outer restore is authoritative; this keeps a
    // reused server tidy between the two consecutive live runs). Never throws.
    try {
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
