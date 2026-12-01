// B-130 P5: three-floor themed raid content, real BlockData interiors,
// per-floor mobs, safe-zone isolation, treasure chests without LootTable,
// extraction clean-to-vanilla, and a real /shop sell payout.
//
// Flow:
//   1. Join fugubot1, OP, clear inventory, snapshot the overworld home.
//   2. /raid rebuild <seed> -> "Raid P5 built" with templates=/mobSpawns=,
//      then /raid start <seed> -> READY/ACTIVE, templates=<u>/36,
//      mobs=<alive>/<planned>.
//   3. /raid map 1/2/3 (the live command is 1-based; the request's 0/1/2
//      numbering refers to the zero-based floors) verifies FACILITY,
//      ARCHIVE, VAULT_FORGE themes, template IDs, chest tiers, mob
//      archetypes, and zero mobs in ENTRANCE/ELEVATOR/EXIT/SECONDARY_EXIT.
//   4. Teleport into one LOOT room per floor, shoot 01/02/03, and probe the
//      real BlockData props (chain/lantern/stairs/barrel/bookshelf/
//      iron_bars/gilded_blackstone/etc.) with /execute if block.
//   5. Teleport near a 1F/2F raid mob, shoot 04, kill it with /damage, and
//      prove the dropped item entity carries raid_loot + the active runId
//      (and is not "orphan").
//   6. Shoot 05 at a P5 treasure chest, prove LootTable is absent and Items
//      are tier-locked oracle-base vanilla materials, withdraw a whole slot,
//      confirm the raid_loot PDC, extract on a LODESTONE, confirm the PDC is
//      gone, then sell the stack with the real /shop sell <item> [qty]
//      command and verify both the chat payout and the /fugu balance delta.
//   7. After the run returns to IDLE, prove fugu_raid has 0 raid mobs,
//      0 raid_loot item entities, and 0 arrows.
//
// Screenshots (auto-prefixed by the harness):
//   01-floor1-facility, 02-floor2-archive, 03-floor3-vault-forge,
//   04-raid-mob-room, 05-treasure-chest.
// Only fugubot1 is used. No production path, player DB, or bags.yml is touched.

import fs from "node:fs";

export const budgetMs = 28 * 60 * 1000;

const BOT = "fugubot1";
// A fixed seed makes the two required Commander runs comparable.
const SEED = 13036;
const EXPECTED_FLOORS = 3;
const MODULES = 36;
const CELLS_PER_FLOOR = MODULES / EXPECTED_FLOORS;
const EXPECTED_TEMPLATES_TOTAL = 36;
const RAID_WORLD = "minecraft:fugu_raid";
// FuguCore / FuguCommandHub rate-limits player commands at 10s. Keep economy
// chat commands 11s apart; raid status/map reads follow P3/P4.
const COMMAND_GAP_MS = 11_000;
const EXTRACT_SECONDS = 5;
const THEMES = ["FACILITY", "ARCHIVE", "VAULT_FORGE"];
const SAFE_TYPES = new Set(["ENTRANCE", "ELEVATOR", "EXIT", "SECONDARY_EXIT"]);

const TIER_ITEMS = {
  TIER_1_FACILITY: new Set([
    "copper_ingot",
    "redstone",
    "lapis_lazuli",
    "glowstone_dust",
    "quartz",
    "raw_iron",
    "iron_ingot",
    "amethyst_shard",
    "raw_gold",
    "gold_ingot",
    "redstone_block",
    "amethyst_block",
    "prismarine_crystals",
  ]),
  TIER_2_ARCHIVE: new Set([
    "gold_ingot",
    "amethyst_block",
    "prismarine_crystals",
    "emerald",
    "raw_iron_block",
    "angler_pottery_sherd",
    "iron_block",
    "ender_pearl",
    "raw_gold_block",
    "nautilus_shell",
    "blaze_rod",
    "golden_apple",
    "gold_block",
    "diamond",
  ]),
  TIER_3_VAULT: new Set([
    "emerald",
    "iron_block",
    "nautilus_shell",
    "golden_apple",
    "gold_block",
    "diamond",
    "echo_shard",
    "ghast_tear",
    "emerald_block",
    "heart_of_the_sea",
    "ancient_debris",
    "netherite_scrap",
  ]),
  TIER_4_ELITE_VAULT: new Set([
    "diamond",
    "echo_shard",
    "totem_of_undying",
    "emerald_block",
    "heart_of_the_sea",
    "ancient_debris",
    "netherite_scrap",
    "diamond_block",
    "enchanted_golden_apple",
    "nether_star",
    "netherite_ingot",
  ]),
};

// Paper stores Bukkit PDC under minecraft:custom_data -> PublicBukkitValues.
const PDC_OPEN = "*[minecraft:custom_data~{PublicBukkitValues:{";
const RAID_LOOT_PREDICATE = `${PDC_OPEN}"fugu_raid:raid_loot":1b}}]`;
const ITEM_LOOT_NBT =
  'Item:{components:{"minecraft:custom_data":{PublicBukkitValues:{"fugu_raid:raid_loot":1b}}}}';
const LOOT_ITEM_SELECTOR = `@e[type=item,nbt={${ITEM_LOOT_NBT}}]`;
const ARROW_SELECTOR = "@e[type=arrow]";
const RAID_MOB_SELECTOR = "@e[tag=fugu_raid_mob]";

let placeSequence = 1;
let lastPacedCommandAt = 0;

function strip(text) {
  return String(text ?? "").replace(/§./g, "").trim();
}

async function rcon(ctx, command) {
  return String(await ctx.rcon.command(command));
}

function field(line, key) {
  const match = new RegExp(`${key}=([^\\s]+)`).exec(String(line ?? ""));
  return match ? match[1] : null;
}

function numeric(line, key) {
  const value = field(line, key);
  return value !== null && /^-?\d+(\.\d+)?$/.test(value) ? Number(value) : null;
}

// P5 may print templates=5/36 in one line and templates=5 in another.
function p5Number(line, key) {
  const match = new RegExp(`${key}=(\\d+)(?:/\\d+)?`).exec(String(line ?? ""));
  return match ? Number(match[1]) : null;
}

function requireField(line, key, expected, label) {
  const actual = field(line, key);
  if (actual !== String(expected)) {
    throw new Error(`${label} ${key}=${actual} (want ${expected}): ${line}`);
  }
}

function logFrom(ctx) {
  return typeof ctx.log.length === "function" ? ctx.log.length() : 0;
}

async function waitForNewLog(ctx, regex, timeoutMs, from = logFrom(ctx)) {
  if (typeof ctx.log.waitForSince === "function" && from > 0) {
    const found = await ctx.log.waitForSince(regex, timeoutMs, from);
    return found.text;
  }
  return String(await ctx.log.waitFor(regex, timeoutMs));
}

function sendCommand(bot, command) {
  bot.chat(command);
  lastPacedCommandAt = Date.now();
}

async function collect(ctx, bot, command, predicate, waitMs = 2_000) {
  const lines = [];
  const listener = (text) => {
    const clean = strip(text);
    if (predicate(clean)) lines.push(clean);
  };
  bot.on("messagestr", listener);
  try {
    sendCommand(bot, command);
    await ctx.sleep(waitMs);
  } finally {
    bot.removeListener("messagestr", listener);
  }
  return lines;
}

async function pace(ctx) {
  const wait = COMMAND_GAP_MS - (Date.now() - lastPacedCommandAt);
  if (wait > 0) await ctx.sleep(wait);
  lastPacedCommandAt = Date.now();
}

async function pacedCommand(ctx, bot, command, predicate, timeoutMs = 25_000) {
  await pace(ctx);
  const heard = ctx.bots.waitMessage(bot, (text) => predicate(strip(text)), timeoutMs);
  heard.catch(() => {});
  sendCommand(bot, command);
  return strip(await heard);
}

async function capture(ctx, bot, name) {
  const file = await ctx.shot(bot, name);
  if (!file) throw new Error(`screenshot ${name} was not written`);
  const stat = fs.statSync(file);
  if (!stat.isFile() || stat.size <= 0) {
    throw new Error(`screenshot ${name} is empty: ${file} (${stat.size} bytes)`);
  }
  return `${name} (${stat.size} bytes)`;
}

function distance(a, b) {
  return Math.hypot(a.x - b.x, a.y - b.y, a.z - b.z);
}

function tc(x, y, z, yaw = 0, pitch = 0) {
  return `${x} ${y} ${z} ${yaw} ${pitch}`;
}

function yawTo(fromX, fromZ, toX, toZ) {
  return (Math.atan2(-(toX - fromX), toZ - fromZ) * 180) / Math.PI;
}

async function tpInRaid(ctx, x, y, z, yaw = 0, pitch = 0) {
  return rcon(ctx, `execute in ${RAID_WORLD} run tp ${BOT} ${tc(x, y, z, yaw, pitch)}`);
}

async function tpTo(ctx, x, y, z, yaw = 0, pitch = 0) {
  await rcon(ctx, `execute as ${BOT} at @s run tp @s ${tc(x, y, z, yaw, pitch)}`);
}

async function dimension(ctx) {
  return strip(await rcon(ctx, `data get entity ${BOT} Dimension`));
}

async function waitForDimension(ctx, predicate, timeoutMs, label) {
  const deadline = Date.now() + timeoutMs;
  let last = "";
  while (Date.now() < deadline) {
    last = await dimension(ctx);
    if (predicate(last)) return last;
    await ctx.sleep(300);
  }
  throw new Error(`${label}: dimension=${last}`);
}

async function waitForOverworld(ctx, timeoutMs = 30_000) {
  return waitForDimension(
    ctx,
    (text) => /minecraft:overworld|"overworld"/.test(text),
    timeoutMs,
    "return to overworld"
  );
}

async function waitForPosition(ctx, bot, predicate, timeoutMs, label) {
  const deadline = Date.now() + timeoutMs;
  let last = bot.entity.position;
  while (Date.now() < deadline) {
    last = bot.entity.position;
    if (predicate(last)) return last;
    await ctx.sleep(200);
  }
  throw new Error(`${label}: pos=${last.x.toFixed(1)},${last.y.toFixed(1)},${last.z.toFixed(1)}`);
}

async function assertNearHome(ctx, bot, home, label, tolerance = 12) {
  const pos = await waitForPosition(
    ctx,
    bot,
    (p) => distance(p, home) <= tolerance,
    15_000,
    `${label} home`
  );
  return `home distance=${distance(pos, home).toFixed(1)}`;
}

async function entityExists(ctx, selector) {
  const reply = await rcon(ctx, `execute in ${RAID_WORLD} if entity ${selector}`);
  if (/test passed/i.test(reply)) return true;
  if (/test failed/i.test(reply)) return false;
  throw new Error(`entity selector did not run (${selector}): ${reply.slice(0, 200)}`);
}

async function waitForEntityState(ctx, selector, present, timeoutMs, label) {
  const deadline = Date.now() + timeoutMs;
  let last = !present;
  while (Date.now() < deadline) {
    last = await entityExists(ctx, selector);
    if (last === present) return last;
    await ctx.sleep(400);
  }
  throw new Error(`${label}: entity present=${last} want ${present} (${selector})`);
}

async function blockIs(ctx, x, y, z, material) {
  const id = String(material).startsWith("#") ? material : `minecraft:${material}`;
  const reply = await rcon(
    ctx,
    `execute in ${RAID_WORLD} if block ${Math.floor(x)} ${Math.floor(y)} ${Math.floor(z)} ${id}`
  );
  return /test passed/i.test(reply);
}

async function findFirstBlock(ctx, attempts, label) {
  for (const attempt of attempts) {
    if (await blockIs(ctx, attempt.x, attempt.y, attempt.z, attempt.mat)) {
      return attempt;
    }
  }
  throw new Error(`${label}: none of ${attempts.length} probed BlockData positions matched`);
}

async function itemPredicateAt(ctx, slot, predicate) {
  const reply = String(
    await rcon(ctx, `execute if items entity ${BOT} container.${slot} ${predicate}`)
  );
  if (/test passed/i.test(reply)) return true;
  if (/test failed/i.test(reply)) return false;
  throw new Error(`item predicate did not run (${predicate}): ${reply.slice(0, 200)}`);
}

async function itemPredicate(ctx, predicate) {
  return itemPredicateAt(ctx, "*", predicate);
}

function runIdPredicate(runId) {
  return `${PDC_OPEN}"fugu_raid:raid_run_id":${JSON.stringify(runId)}}}]`;
}

function runIdItemSelector(runId) {
  return (
    '@e[type=item,nbt={Item:{components:{"minecraft:custom_data":' +
    `{PublicBukkitValues:{"fugu_raid:raid_loot":1b,"fugu_raid:raid_run_id":${JSON.stringify(runId)}}}}}}]`
  );
}

const ORPHAN_ITEM_SELECTOR =
  '@e[type=item,nbt={Item:{components:{"minecraft:custom_data":' +
  '{PublicBukkitValues:{"fugu_raid:raid_loot":1b,"fugu_raid:raid_run_id":"orphan"}}}}}]';

// ---- status / map parsing -------------------------------------------------

async function readStatus(ctx, bot) {
  const lines = await collect(
    ctx,
    bot,
    "/raid status",
    (line) => line.includes("state=") && line.includes("modules="),
    3_000
  );
  const line = lines.join(" ");
  if (!line) throw new Error("no /raid status reply");
  return line;
}

function assertP5Status(line, seed) {
  requireField(line, "state", "READY", "P5 status");
  requireField(line, "run", "ACTIVE", "P5 status");
  requireField(line, "seed", seed, "P5 status");
  requireField(line, "floors", EXPECTED_FLOORS, "P5 status");
  const templates = /templates=(\d+)\/(\d+)/.exec(line);
  if (!templates) throw new Error(`P5 status missing templates=<u>/36: ${line}`);
  const unique = Number(templates[1]);
  const total = Number(templates[2]);
  if (total !== EXPECTED_TEMPLATES_TOTAL || unique < 3) {
    throw new Error(`P5 status templates=${unique}/${total}: ${line}`);
  }
  const mobs = /mobs=(\d+)\/(\d+)/.exec(line);
  if (!mobs) throw new Error(`P5 status missing mobs=<alive>/<planned>: ${line}`);
  const alive = Number(mobs[1]);
  const planned = Number(mobs[2]);
  if (!(planned > 0) || !(alive > 0)) {
    throw new Error(`P5 status mobs=${alive}/${planned}: ${line}`);
  }
  if (!(numeric(line, "participants") >= 1)) throw new Error(`P5 status participants: ${line}`);
  if (!(numeric(line, "remainingSec") > 0)) throw new Error(`P5 status remainingSec: ${line}`);
  const runId = field(line, "runId");
  if (runId === null || runId === "none") throw new Error(`P5 status runId: ${line}`);
  return { unique, total, alive, planned, runId };
}

async function waitForP5Active(ctx, bot, seed, timeoutMs = 90_000) {
  const deadline = Date.now() + timeoutMs;
  let last = "";
  while (Date.now() < deadline) {
    last = await readStatus(ctx, bot);
    if (field(last, "run") === "ACTIVE" && numeric(last, "participants") >= 1) {
      try {
        const info = assertP5Status(last, seed);
        return { line: last, ...info };
      } catch (err) {
        // The P5 tail (templates/mobs) can trail the ACTIVE transition by a tick.
        last = `${last} :: ${err.message}`;
      }
    }
    await ctx.sleep(1_000);
  }
  throw new Error(`run never became P5 ACTIVE seed=${seed}: ${last}`);
}

async function waitForRunIdle(ctx, bot, label, timeoutMs = 40_000) {
  const deadline = Date.now() + timeoutMs;
  let last = "";
  while (Date.now() < deadline) {
    last = await readStatus(ctx, bot);
    if (field(last, "run") === "IDLE") return last;
    await ctx.sleep(1_000);
  }
  throw new Error(`${label}: run not IDLE: ${last}`);
}

async function ensureNoActiveRun(ctx, bot) {
  const status = await readStatus(ctx, bot);
  if (field(status, "run") !== "ACTIVE") return status;
  sendCommand(bot, "/raid leave");
  await ctx.sleep(2_000);
  return waitForRunIdle(ctx, bot, "pre-run cleanup", 45_000);
}

function parseCellLine(line) {
  const floor = /floor=(-?\d+)/.exec(line);
  const cell = /cell=(-?\d+),(-?\d+)/.exec(line);
  const type = /type=([A-Z_]+)/.exec(line);
  const size = /size=(\d+)x(\d+)/.exec(line);
  if (!floor || !cell || !type || !size) throw new Error(`bad cell line: ${line}`);
  const theme = field(line, "theme");
  const template = field(line, "template");
  if (!theme) throw new Error(`cell missing theme=: ${line}`);
  if (!template) throw new Error(`cell missing template=: ${line}`);
  return {
    floor: Number(floor[1]),
    x: Number(cell[1]),
    z: Number(cell[2]),
    type: type[1],
    w: Number(size[1]),
    d: Number(size[2]),
    theme,
    template,
    raw: line,
  };
}

function parseChestLine(line) {
  const coords = /chest=(-?\d+),(-?\d+),(-?\d+)/.exec(line);
  const floor = /floor=(-?\d+)/.exec(line);
  if (!coords || !floor) throw new Error(`bad chest line: ${line}`);
  const tier = field(line, "tier");
  if (!tier) throw new Error(`chest missing tier=: ${line}`);
  const chestCell = field(line, "cell");
  let cell = null;
  if (chestCell) {
    const parts = chestCell.split(",").map(Number);
    if (parts.length === 2 && parts.every(Number.isFinite)) cell = { x: parts[0], z: parts[1] };
  }
  return {
    x: Number(coords[1]),
    y: Number(coords[2]),
    z: Number(coords[3]),
    floor: Number(floor[1]),
    tier,
    cell,
    raw: line,
  };
}

function parseMobLine(line) {
  const coords = /mob=(-?\d+),(-?\d+),(-?\d+)/.exec(line);
  const floor = /floor=(-?\d+)/.exec(line);
  const archetype = field(line, "archetype");
  if (!coords || !floor || !archetype) throw new Error(`bad mob line: ${line}`);
  const mobCell = field(line, "cell");
  let cell = null;
  if (mobCell) {
    const parts = mobCell.split(",").map(Number);
    if (parts.length === 2 && parts.every(Number.isFinite)) cell = { x: parts[0], z: parts[1] };
  }
  return {
    x: Number(coords[1]),
    y: Number(coords[2]),
    z: Number(coords[3]),
    floor: Number(floor[1]),
    archetype: archetype.toUpperCase(),
    cell,
    raw: line,
  };
}

function parseExtractLine(line) {
  const coords = /extract=(-?\d+),(-?\d+),(-?\d+)/.exec(line);
  const floor = /floor=(-?\d+)/.exec(line);
  const id = /id=(primary|secondary)/.exec(line);
  if (!coords || !floor || !id) throw new Error(`bad extract line: ${line}`);
  return {
    x: Number(coords[1]),
    y: Number(coords[2]),
    z: Number(coords[3]),
    floor: Number(floor[1]),
    id: id[1],
    raw: line,
  };
}

async function readFloorMap(ctx, bot, floorIndex, base, seed) {
  const floorArg = floorIndex + base;
  const lines = await collect(
    ctx,
    bot,
    `/raid map ${floorArg}`,
    (line) =>
      line.includes("seed=") ||
      line.includes("cell=") ||
      line.includes("elevator=") ||
      line.includes("chest=") ||
      line.includes("extract=") ||
      line.includes("mob="),
    5_000
  );
  const head = lines.find(
    (line) => line.includes("seed=") && line.includes("floors=") && line.includes("modules=")
  );
  if (!head) throw new Error(`no floor map header: ${lines.join(" | ").slice(0, 300)}`);
  requireField(head, "seed", seed, "map");
  requireField(head, "floors", EXPECTED_FLOORS, "map");
  requireField(head, "modules", MODULES, "map");
  const sepX = numeric(head, "floorSepX");
  if (sepX === null) throw new Error(`map missing floorSepX: ${head}`);
  const sizeRange = field(head, "sizeRange");
  if (!sizeRange || !/^\d+-\d+$/.test(sizeRange)) {
    throw new Error(`map sizeRange: ${head}`);
  }
  const [minRoom, maxRoom] = sizeRange.split("-").map(Number);
  if (maxRoom < minRoom) throw new Error(`map sizeRange: ${head}`);
  const stride = numeric(head, "cellStride") ?? numeric(head, "stride") ?? maxRoom;

  const cells = lines
    .filter(
      (line) => line.includes("cell=") && line.includes("type=") && line.includes("size=")
    )
    .map(parseCellLine);
  if (cells.length !== CELLS_PER_FLOOR) {
    throw new Error(
      `/raid map ${floorArg} cells=${cells.length} (want ${CELLS_PER_FLOOR}): ${lines.join(" | ").slice(0, 300)}`
    );
  }
  for (const cell of cells) {
    if (cell.floor !== floorIndex) throw new Error(`/raid map ${floorArg} leaked ${cell.raw}`);
  }
  const chests = lines
    .filter((line) => line.startsWith("chest="))
    .map(parseChestLine);
  if (!chests.length) throw new Error(`/raid map ${floorArg} has no chest= lines`);
  for (const chest of chests) {
    if (chest.floor !== floorIndex) throw new Error(`/raid map ${floorArg} leaked ${chest.raw}`);
  }
  const mobs = lines
    .filter((line) => line.includes("mob=") && line.includes("archetype="))
    .map(parseMobLine);
  for (const mob of mobs) {
    if (mob.floor !== floorIndex) throw new Error(`/raid map ${floorArg} leaked ${mob.raw}`);
  }
  const extracts = lines
    .filter((line) => line.includes("extract="))
    .map(parseExtractLine)
    .filter((point) => point.floor === floorIndex);
  return { head, stride, floorSepX: sepX, minRoom, maxRoom, cells, chests, mobs, extracts };
}

// The live RaidCommand is 1-based (P3/P4), but the P5 brief uses 0/1/2.
// Detect which argument convention this server exposes, then read floors by
// index so either implementation is exercised correctly.
async function detectMapBase(ctx, bot, seed) {
  for (const candidate of [1, 0]) {
    const lines = await collect(
      ctx,
      bot,
      `/raid map ${candidate}`,
      (line) =>
        line.includes("seed=") ||
        line.includes("cell=") ||
        line.includes("chest=") ||
        line.includes("mob="),
      5_000
    );
    const cells = lines
      .filter(
        (line) => line.includes("cell=") && line.includes("type=") && line.includes("size=")
      )
      .map(parseCellLine);
    if (!cells.length) continue;
    const base = candidate - cells[0].floor;
    if (base === 0 || base === 1) {
      ctx.note(`/raid map base=${base} (probe ${candidate} -> floor=${cells[0].floor})`);
      return base;
    }
  }
  throw new Error(`/raid map did not return P5 cells (seed=${seed})`);
}

function cellOfPoint(point, floor, stride, floorSepX) {
  return {
    x: Math.floor((point.x - floor * floorSepX) / stride),
    z: Math.floor(point.z / stride),
  };
}

function sameCell(entry, floor, cell, stride, floorSepX) {
  const at = entry.cell ?? cellOfPoint(entry, floor, stride, floorSepX);
  return at.x === cell.x && at.z === cell.z;
}

function validateFloorContent(floorIndex, map) {
  const theme = THEMES[floorIndex];
  for (const cell of map.cells) {
    if (cell.theme !== theme) {
      throw new Error(`floor ${floorIndex} theme=${cell.theme} want ${theme}: ${cell.raw}`);
    }
    if (!cell.template || !cell.template.startsWith(`${theme}_`)) {
      throw new Error(`floor ${floorIndex} template=${cell.template}: ${cell.raw}`);
    }
  }
  const allowedTiers =
    floorIndex === 0
      ? ["TIER_1_FACILITY"]
      : floorIndex === 1
        ? ["TIER_2_ARCHIVE"]
        : ["TIER_3_VAULT", "TIER_4_ELITE_VAULT"];
  for (const chest of map.chests) {
    if (!allowedTiers.includes(chest.tier)) {
      throw new Error(`floor ${floorIndex} chest tier=${chest.tier}: ${chest.raw}`);
    }
  }
  const safeCells = new Set(
    map.cells
      .filter((cell) => SAFE_TYPES.has(cell.type))
      .map((cell) => `${cell.x},${cell.z}`)
  );
  if (safeCells.size === 0) throw new Error(`floor ${floorIndex} has no safe-zone cell`);
  const prefix = floorIndex === 0 ? "FACILITY_" : floorIndex === 1 ? "ARCHIVE_" : "VAULT_";
  for (const mob of map.mobs) {
    if (!mob.archetype) throw new Error(`floor ${floorIndex} mob without archetype: ${mob.raw}`);
    const elite = floorIndex === 2 && mob.archetype.startsWith("ELITE_");
    if (!mob.archetype.startsWith(prefix) && !elite) {
      throw new Error(`floor ${floorIndex} mob archetype=${mob.archetype}: ${mob.raw}`);
    }
    const at =
      mob.cell ?? cellOfPoint(mob, floorIndex, map.stride, map.floorSepX);
    if (safeCells.has(`${at.x},${at.z}`)) {
      throw new Error(`safe-zone mob on floor ${floorIndex} cell=${at.x},${at.z}: ${mob.raw}`);
    }
  }
  return { theme, safeCells, allowedTiers };
}

// ---- room geometry and BlockData probes ----------------------------------

function roomGeometry(cell, stride) {
  const W = cell.w;
  const D = cell.d;
  const rx0 = Math.floor((stride - W) / 2);
  const rx1 = rx0 + W - 1;
  const rz0 = Math.floor((stride - D) / 2);
  const rz1 = rz0 + D - 1;
  const mid = Math.floor(stride / 2);
  return { W, D, rx0, rx1, rz0, rz1, mid };
}

function toWorld(floor, cell, floorSepX, stride, lx, lz) {
  return {
    x: floor * floorSepX + cell.x * stride + lx,
    z: cell.z * stride + lz,
  };
}

function wallSpots(geo, floor, cell, floorSepX, stride) {
  const { rx0, rx1, rz0, rz1, mid } = geo;
  const ns = [];
  for (const offset of [2, 6, 10]) {
    const t = rx0 + offset;
    if (t < rx0 + 1 || t > rx1 - 1 || Math.abs(t - mid) <= 2) continue;
    ns.push(t);
  }
  const ew = [];
  for (const offset of [2, 6, 10]) {
    const t = rz0 + offset;
    if (t < rz0 + 1 || t > rz1 - 1 || Math.abs(t - mid) <= 2) continue;
    ew.push(t);
  }
  const spots = [];
  // Round-robin so the first eight candidates are two wall slots on every
  // side, regardless of which two non-door faces a template decorates.
  const maxOffsets = Math.max(ns.length, ew.length);
  for (let i = 0; i < maxOffsets; i += 1) {
    if (ns[i] !== undefined) {
      const n = toWorld(floor, cell, floorSepX, stride, ns[i], rz0);
      const s = toWorld(floor, cell, floorSepX, stride, ns[i], rz1);
      spots.push({ x: n.x, z: n.z, side: "N" }, { x: s.x, z: s.z, side: "S" });
    }
    if (ew[i] !== undefined) {
      const w = toWorld(floor, cell, floorSepX, stride, rx0, ew[i]);
      const e = toWorld(floor, cell, floorSepX, stride, rx1, ew[i]);
      spots.push({ x: w.x, z: w.z, side: "W" }, { x: e.x, z: e.z, side: "E" });
    }
  }
  return spots.slice(0, 8);
}

function insetWallSpots(spots) {
  return spots.map((spot) => {
    if (spot.side === "N") return { ...spot, z: spot.z + 1 };
    if (spot.side === "S") return { ...spot, z: spot.z - 1 };
    if (spot.side === "W") return { ...spot, x: spot.x + 1 };
    return { ...spot, x: spot.x - 1 };
  });
}

function quadrantSpots(geo, floor, cell, floorSepX, stride) {
  const { rx0, rx1, rz0, rz1, mid } = geo;
  // Round-robin the quadrants so the first eight samples cover NW/NE/SW/SE
  // twice each, not just the north half of the room.
  const local = [
    [rx0 + 1, rz0 + 1],
    [mid + 2, rz0 + 1],
    [rx0 + 1, mid + 2],
    [mid + 2, mid + 2],
    [rx0 + 2, rz0 + 1],
    [mid + 3, rz0 + 1],
    [rx0 + 1, mid + 3],
    [mid + 3, mid + 2],
    [rx0 + 2, rz0 + 2],
    [mid + 2, rz0 + 2],
    [rx0 + 2, mid + 2],
    [mid + 2, mid + 3],
  ];
  const out = [];
  for (const [lx, lz] of local) {
    if (lx < rx0 + 1 || lx > rx1 - 1 || lz < rz0 + 1 || lz > rz1 - 1) continue;
    if (Math.abs(lx - mid) <= 1 || Math.abs(lz - mid) <= 1) continue;
    const p = toWorld(floor, cell, floorSepX, stride, lx, lz);
    out.push({ x: p.x, z: p.z });
  }
  return out.slice(0, 8);
}

function themeAttempts(theme, geo, floor, cell, floorSepX, stride, baseY) {
  const wallFace = wallSpots(geo, floor, cell, floorSepX, stride);
  // Some catalog props replace the wall block, others sit on the inner face.
  const wall = [...wallFace, ...insetWallSpots(wallFace)];
  const quad = quadrantSpots(geo, floor, cell, floorSepX, stride);
  const themeSpots = [];
  const lights = [];
  const stairs = [];
  const add = (target, spots, mats, lys) => {
    for (const spot of spots) {
      for (const mat of mats) {
        for (const ly of lys) {
          target.push({ x: spot.x, y: baseY + ly, z: spot.z, mat });
        }
      }
    }
  };
  if (theme === "FACILITY") {
    add(themeSpots, wall, ["barrel"], [1, 2]);
    add(themeSpots, wall, ["blast_furnace", "smoker"], [1]);
    add(themeSpots, wall, ["bookshelf"], [1, 2]);
    add(themeSpots, wall, ["iron_bars"], [2, 3]);
    add(themeSpots, quad, ["barrel", "blast_furnace", "smoker", "bookshelf", "iron_bars"], [1, 2]);
  } else if (theme === "ARCHIVE") {
    add(themeSpots, wall, ["bookshelf"], [1, 2]);
    add(themeSpots, wall, ["iron_bars"], [2, 3]);
    add(themeSpots, wall, ["prismarine", "dark_prismarine"], [1]);
    add(themeSpots, wall, ["cyan_stained_glass"], [2]);
    add(themeSpots, wall, ["chiseled_quartz_block"], [1]);
    add(
      themeSpots,
      quad,
      ["bookshelf", "iron_bars", "prismarine", "dark_prismarine", "cyan_stained_glass", "chiseled_quartz_block"],
      [1, 2]
    );
  } else {
    add(themeSpots, wall, ["gilded_blackstone", "gold_block"], [0, 1, 2, 3]);
    add(themeSpots, wall, ["iron_bars"], [2, 3]);
    add(themeSpots, wall, ["blast_furnace", "smoker"], [1]);
    add(themeSpots, quad, ["gilded_blackstone", "gold_block"], [0, 1, 2, 3]);
  }
  add(lights, quad, ["iron_chain", "chain"], [4]);
  add(lights, quad, ["lantern", "soul_lantern"], [3]);
  add(
    lights,
    quad,
    ["sea_lantern", "glowstone", "shroomlight", "redstone_lamp", "lantern", "soul_lantern"],
    [3, 5]
  );
  add(stairs, quad, ["#minecraft:stairs"], [1]);
  return { themeSpots, lights, stairs };
}

function standNearChest(chest, cell, map, distance = 2.5) {
  const geo = roomGeometry(cell, map.stride);
  const centerX = cell.floor * map.floorSepX + cell.x * map.stride + geo.mid + 0.5;
  // Catalog chests are NW/NE/SW outer corners. Their reservation keeps the
  // chest z fixed and opens the x corridor toward the hub, so stand on that
  // guaranteed AIR line instead of a diagonal that may hit a decoration.
  const x = chest.x + 0.5 + (chest.x + 0.5 < centerX ? distance : -distance);
  const z = chest.z + 0.5;
  return {
    x,
    y: chest.y,
    z,
    yaw: yawTo(x, z, chest.x + 0.5, chest.z + 0.5),
  };
}

function pickLootRoom(map) {
  const lootCells = map.cells.filter((cell) => cell.type === "LOOT");
  const scored = lootCells
    .map((cell) => ({
      cell,
      chests: map.chests.filter((chest) =>
        sameCell(chest, cell.floor, cell, map.stride, map.floorSepX)
      ),
    }))
    .filter((entry) => entry.chests.length > 0)
    .sort(
      (a, b) =>
        b.cell.w * b.cell.d - a.cell.w * a.cell.d ||
        b.chests.length - a.chests.length ||
        a.cell.x - b.cell.x ||
        a.cell.z - b.cell.z
    );
  if (!scored.length) throw new Error(`floor ${map.cells[0]?.floor}: no LOOT room with a chest`);
  return scored[0];
}

async function verifyThemeContent(ctx, map, room, floorIndex, floorBaseY) {
  const { cell, chests } = room;
  const geo = roomGeometry(cell, map.stride);
  const baseY = chests[0].y - 1;
  if (floorBaseY !== null && floorBaseY !== baseY) {
    ctx.note(`floor ${floorIndex} chest baseY=${baseY} first-seen=${floorBaseY}`);
  }
  const groups = themeAttempts(
    THEMES[floorIndex],
    geo,
    floorIndex,
    cell,
    map.floorSepX,
    map.stride,
    baseY
  );
  const hit = await findFirstBlock(
    ctx,
    groups.themeSpots,
    `floor ${floorIndex} ${THEMES[floorIndex]} themed prop`
  );
  const light = await findFirstBlock(
    ctx,
    groups.lights,
    `floor ${floorIndex} ${THEMES[floorIndex]} light`
  );
  let stair = null;
  try {
    stair = await findFirstBlock(
      ctx,
      groups.stairs,
      `floor ${floorIndex} ${THEMES[floorIndex]} stairs`
    );
  } catch (err) {
    ctx.note(`${err.message}; this template may not place BENCH/DAIS stairs`);
  }
  ctx.note(
    `floor ${floorIndex} interior ${hit.mat}@${hit.x},${hit.y},${hit.z} ` +
      `light=${light.mat}@${light.x},${light.y},${light.z} ` +
      `stairs=${stair ? `${stair.mat}@${stair.x},${stair.y},${stair.z}` : "not-required"} ` +
      `(template=${cell.template} cell=${cell.x},${cell.z})`
  );
  return {
    baseY,
    hit,
    light,
    stair,
    geo,
  };
}

// ---- raid lifecycle -------------------------------------------------------

function assertBuiltLine(line, seed) {
  if (!/Raid P5 built/.test(line)) throw new Error(`built log missing P5 marker: ${line}`);
  requireField(line, "seed", seed, "built");
  requireField(line, "floors", EXPECTED_FLOORS, "built");
  // P5's completion log uses cells=<c>; P3/P4 used modules=<m>.
  const cells = p5Number(line, "cells") ?? p5Number(line, "modules");
  if (!(cells > 0)) throw new Error(`built cells=${cells}: ${line}`);
  const templates = p5Number(line, "templates");
  const mobSpawns = p5Number(line, "mobSpawns");
  if (!(templates >= 3)) throw new Error(`built templates=${templates}: ${line}`);
  // The live status check below proves planned>0/alive>0 after /raid start;
  // the build line only has to carry the field.
  if (mobSpawns === null || mobSpawns < 0) {
    throw new Error(`built mobSpawns=${mobSpawns}: ${line}`);
  }
  return { cells, templates, mobSpawns };
}

async function rebuildP5(ctx, bot, seed) {
  await ensureNoActiveRun(ctx, bot);
  const from = logFrom(ctx);
  const builtWait = waitForNewLog(
    ctx,
    new RegExp(`Raid P5 built[^\\r\\n]*seed=${seed}[^\\r\\n]*`),
    210_000,
    from
  );
  builtWait.catch(() => {});
  sendCommand(bot, `/raid rebuild ${seed}`);
  const line = await builtWait;
  const info = assertBuiltLine(line, seed);
  return { line, ...info };
}

async function startP5Run(ctx, bot, seed) {
  const from = logFrom(ctx);
  const startedWait = waitForNewLog(
    ctx,
    new RegExp(`Raid P[45] run started[^\\r\\n]*seed=${seed}[^\\r\\n]*`),
    120_000,
    from
  );
  startedWait.catch(() => {});
  await rcon(ctx, `effect give ${BOT} resistance 1800 4 true`);
  sendCommand(bot, `/raid start ${seed}`);
  const started = await startedWait;
  const runId = field(started, "runId");
  if (runId === null || runId === "none") throw new Error(`run started runId: ${started}`);
  await waitForDimension(ctx, (text) => /fugu_raid/i.test(text), 60_000, `seed=${seed} teleport`);
  const active = await waitForP5Active(ctx, bot, seed);
  if (active.runId !== runId) {
    throw new Error(`status runId=${active.runId} want ${runId}: ${active.line}`);
  }
  return { started, active, runId };
}

// ---- mob / loot / shop ----------------------------------------------------

async function pickMob(ctx, maps) {
  for (const floorIndex of [1, 0]) {
    const map = maps[floorIndex];
    if (!map.mobs.length) continue;
    const mob = map.mobs[0];
    const geoCell =
      map.cells.find((cell) =>
        sameCell(mob, floorIndex, cell, map.stride, map.floorSepX)
      ) ?? map.cells[0];
    return { mob, map, floorIndex, cell: geoCell };
  }
  throw new Error("no mob= line on 1F or 2F");
}

async function shootMobRoom(ctx, bot, pick) {
  const { mob, map, floorIndex, cell } = pick;
  const geo = roomGeometry(cell, map.stride);
  const centerX =
    floorIndex * map.floorSepX + cell.x * map.stride + geo.mid + 0.5;
  const centerZ = cell.z * map.stride + geo.mid + 0.5;
  // Mob slots are the quadrant inner corners (M-2/M+2), so the reserved P0
  // hub at the slot centre is always open, ~2.8 blocks from the target, and
  // cannot be inside a decoration or wall.
  const px = centerX;
  const pz = centerZ;
  const yaw = yawTo(px, pz, mob.x + 0.5, mob.z + 0.5);
  // Slow the target pack so the screenshot and the kill command stay stable.
  await rcon(
    ctx,
    `execute in ${RAID_WORLD} run effect give @e[tag=fugu_raid_mob] minecraft:slowness 30 10 true`
  );
  await tpInRaid(ctx, px, mob.y, pz, yaw, 15);
  await ctx.sleep(1_000);
  const nearReply = await rcon(
    ctx,
    `execute in ${RAID_WORLD} positioned ${mob.x} ${mob.y} ${mob.z} ` +
      `if entity @e[tag=fugu_raid_mob,distance=..8]`
  );
  if (!/test passed/i.test(nearReply)) {
    throw new Error(`no raid mob near ${mob.x},${mob.y},${mob.z}: ${nearReply.slice(0, 160)}`);
  }
  const shot = await capture(ctx, bot, "raid-mob-room");
  return { shot, px, pz, yaw };
}

async function killMobAndCheckLoot(ctx, bot, runId, mob, position) {
  const beforeLoot = await entityExists(ctx, LOOT_ITEM_SELECTOR);
  if (beforeLoot) throw new Error("raid_loot item entity existed before the mob kill");
  const reply = await rcon(
    ctx,
    `execute in ${RAID_WORLD} run execute as ${BOT} at @s run ` +
      `damage @e[tag=fugu_raid_mob,sort=nearest,limit=1] 500 ` +
      `minecraft:player_attack by ${BOT}`
  );
  ctx.note(`damage reply: ${strip(reply).slice(0, 180) || "(empty)"}`);
  await waitForEntityState(
    ctx,
    LOOT_ITEM_SELECTOR,
    true,
    25_000,
    "mob loot item entity"
  );
  const totalLoot = await entityExists(ctx, LOOT_ITEM_SELECTOR);
  const withRun = await entityExists(ctx, runIdItemSelector(runId));
  const orphan = await entityExists(ctx, ORPHAN_ITEM_SELECTOR);
  if (!totalLoot) throw new Error("raid_loot item entity disappeared");
  if (!withRun) throw new Error(`no raid_loot item with runId=${runId}`);
  if (orphan) throw new Error("raid_loot item with orphan runId still exists");
  const nearest = strip(
    await rcon(ctx, `execute in ${RAID_WORLD} run data get entity @e[type=item,sort=nearest,limit=1]`)
  );
  ctx.note(`nearest item entity: ${nearest.slice(0, 400)}`);
  return {
    beforeLoot,
    totalLoot,
    withRun,
    orphan,
    detail: `lootBefore=${beforeLoot} lootAfter=${totalLoot} runId=${withRun} orphan=${orphan} mob=${mob.x},${mob.y},${mob.z} at ${position.px.toFixed(1)},${position.pz.toFixed(1)}`,
  };
}

async function chestLeaf(ctx, chest, path) {
  return rcon(
    ctx,
    `execute as ${BOT} at @s run data get block ${chest.x} ${chest.y} ${chest.z} ${path}`
  );
}

async function chestSlotId(ctx, chest, slot) {
  const reply = await chestLeaf(ctx, chest, `Items[{Slot:${slot}b}].id`);
  const match = /"([a-z0-9_]+:[a-z0-9_./]+)"/.exec(reply);
  return match ? match[1] : null;
}

function parseCountReply(reply) {
  const match = /(\d+)\s*$/.exec(String(reply ?? ""));
  return match ? Number(match[1]) : 0;
}

async function chestSlotCount(ctx, chest, slot) {
  return parseCountReply(await chestLeaf(ctx, chest, `Items[{Slot:${slot}b}].count`));
}

function waitWindow(bot, timeoutMs) {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      bot.removeListener("windowOpen", onOpen);
      reject(new Error("chest window timeout"));
    }, timeoutMs);
    function onOpen(window) {
      clearTimeout(timer);
      bot.removeListener("windowOpen", onOpen);
      resolve(window);
    }
    bot.once("windowOpen", onOpen);
  });
}

// mineflayer's openChest writes block_place.hand as 0, which 26.1's mapper rejects.
async function openChestWindow(ctx, bot, chest, stand) {
  const at = stand ?? {
    x: chest.x + 0.5,
    y: chest.y,
    z: chest.z + 2.5,
    yaw: 180,
  };
  await tpTo(ctx, at.x, at.y, at.z, at.yaw ?? 180, 20);
  await ctx.sleep(900);
  const Vec = bot.entity.position.constructor;
  let block = null;
  const deadline = Date.now() + 6_000;
  while (Date.now() < deadline) {
    block = bot.blockAt(new Vec(chest.x, chest.y, chest.z));
    if (block && block.name === "chest") break;
    await ctx.sleep(150);
  }
  if (!block || block.name !== "chest") {
    throw new Error(`chest block is ${block ? block.name : "unloaded"} at ${chest.x},${chest.y},${chest.z}`);
  }
  await bot.lookAt(new Vec(chest.x + 0.5, chest.y + 0.5, chest.z + 0.5), true);
  const beforeId = bot.currentWindow ? bot.currentWindow.id : null;
  const pending = waitWindow(bot, 5_000);
  placeSequence += 1;
  bot._client.write("block_place", {
    hand: "main_hand",
    location: new Vec(chest.x, chest.y, chest.z),
    direction: 4,
    cursorX: 0.5,
    cursorY: 0.5,
    cursorZ: 0.5,
    insideBlock: false,
    worldBorderHit: false,
    sequence: placeSequence,
  });
  let window = null;
  try {
    window = await pending;
  } catch (err) {
    window = bot.currentWindow;
    ctx.note(`chest windowOpen missed: ${err.message}`);
  }
  if (!window || window.id === beforeId) {
    throw new Error(`chest did not open at ${chest.x},${chest.y},${chest.z}`);
  }
  await ctx.sleep(500);
  return window;
}

async function closeChestWindow(bot, window, ctx) {
  try {
    bot.closeWindow(window);
  } catch (err) {
    ctx.note(`close chest: ${err.message}`);
  }
  await ctx.sleep(400);
}

async function assertNoLootTable(ctx, chest, label) {
  const reply = strip(await chestLeaf(ctx, chest, "LootTable"));
  if (/simple_dungeon|chests\//i.test(reply) || /LootTable\s*[:=]\s*"?[a-z0-9_:./]+/i.test(reply)) {
    throw new Error(`${label} chest ${chest.x},${chest.y},${chest.z} still has LootTable: ${reply.slice(0, 200)}`);
  }
  return reply;
}

async function moveChestSlot(ctx, chest, slot, target) {
  const reply = await rcon(
    ctx,
    `execute as ${BOT} at @s run item replace entity ${BOT} ${target} ` +
      `from block ${chest.x} ${chest.y} ${chest.z} container.${slot}`
  );
  if (!/replaced/i.test(reply)) {
    throw new Error(`chest slot ${slot} -> ${target} failed: ${reply.slice(0, 200)}`);
  }
}

async function withdrawTreasure(ctx, bot, chest, tier, stand) {
  const allowed = TIER_ITEMS[tier];
  if (!allowed) throw new Error(`unknown chest tier ${tier}`);
  const window = await openChestWindow(ctx, bot, chest, stand);
  let chosen = null;
  try {
    for (let slot = 0; slot < 27; slot += 1) {
      const id = await chestSlotId(ctx, chest, slot);
      if (!id) continue;
      const name = id.replace(/^minecraft:/, "");
      if (!allowed.has(name)) {
        ctx.note(`chest slot ${slot} ${id} is outside ${tier}; skipping`);
        continue;
      }
      const count = await chestSlotCount(ctx, chest, slot);
      if (!(count > 0)) continue;
      chosen = { slot, id, name, count };
      break;
    }
    if (!chosen) throw new Error(`chest ${chest.x},${chest.y},${chest.z} has no ${tier} item`);
    // hotbar.0 was cleared before the run, so this can never overwrite gear.
    await moveChestSlot(ctx, chest, chosen.slot, "hotbar.0");
    await ctx.sleep(400);
  } finally {
    await closeChestWindow(bot, window, ctx);
  }
  await ctx.sleep(1_000);
  const serverId = await rcon(ctx, `data get entity ${BOT} Inventory[{Slot:0b}].id`);
  const idMatch = /"([^"]+)"/.exec(serverId);
  if (!idMatch || idMatch[1] !== chosen.id) {
    throw new Error(`hotbar.0 id=${idMatch ? idMatch[1] : "none"} want ${chosen.id}: ${serverId}`);
  }
  const serverCount = parseCountReply(
    await rcon(ctx, `data get entity ${BOT} Inventory[{Slot:0b}].count`)
  );
  if (serverCount !== chosen.count) {
    throw new Error(`hotbar.0 count=${serverCount} want ${chosen.count}`);
  }
  return { ...chosen, serverCount };
}

async function assertSlotLootTag(ctx, slot, runId, label) {
  const loot = await itemPredicateAt(ctx, slot, `${PDC_OPEN}"fugu_raid:raid_loot":1b}}]`);
  const run = await itemPredicateAt(
    ctx,
    slot,
    `${PDC_OPEN}"fugu_raid:raid_run_id":${JSON.stringify(runId)}}}]`
  );
  if (!loot || !run) {
    throw new Error(`${label}: slot ${slot} loot=${loot} run=${run}`);
  }
  return { loot, run };
}

async function extractAt(ctx, bot, point, home, label) {
  await rcon(ctx, `effect give ${BOT} resistance 900 4 true`);
  // Teleporting onto the centre both loads the chunk for the block predicate
  // and starts the 5s channel from the LODESTONE.
  await tpInRaid(ctx, point.x + 0.5, point.y + 1, point.z + 0.5, 0, 0);
  await ctx.sleep(600);
  const lodestone = await rcon(
    ctx,
    `execute in ${RAID_WORLD} if block ${point.x} ${point.y} ${point.z} minecraft:lodestone`
  );
  if (!/test passed/i.test(lodestone)) {
    throw new Error(`${label}: extract point is not LODESTONE: ${lodestone.slice(0, 160)}`);
  }
  await ctx.sleep((EXTRACT_SECONDS + 12) * 1_000);
  await waitForOverworld(ctx, 45_000);
  await ctx.sleep(1_500);
  const room = await assertNearHome(ctx, bot, home, label);
  return room;
}

async function balanceMinor(ctx, bot) {
  const line = await pacedCommand(
    ctx,
    bot,
    "/fugu balance",
    (text) => text.includes("の残高="),
    20_000
  );
  const match = /残高=([0-9]+(?:\.[0-9]+)?)/.exec(line);
  if (!match) throw new Error(`balance missing: ${line}`);
  const [whole, frac = ""] = match[1].split(".");
  return Number(whole) * 100 + Number(`${frac}00`.slice(0, 2));
}

async function sellWithShop(ctx, bot, material, qty) {
  const beforeBalance = await balanceMinor(ctx, bot);
  const line = await pacedCommand(
    ctx,
    bot,
    `/shop sell ${material} ${qty}`,
    (text) =>
      /売却:|買い取れません|持っていません|数量|売却に失敗/.test(text),
    30_000
  );
  if (!line.includes("売却:")) throw new Error(`/shop sell was refused: ${line}`);
  const totalMatch = /\+([0-9]+(?:\.[0-9]+)?)/.exec(line);
  if (!totalMatch) throw new Error(`/shop sell payout missing: ${line}`);
  const [whole, frac = ""] = totalMatch[1].split(".");
  const total = Number(whole) * 100 + Number(`${frac}00`.slice(0, 2));
  const afterBalance = await balanceMinor(ctx, bot);
  if (afterBalance !== beforeBalance + total) {
    throw new Error(
      `/shop sell balance ${beforeBalance} -> ${afterBalance}, want +${total}`
    );
  }
  return { line, total, beforeBalance, afterBalance };
}

// ---- main -----------------------------------------------------------------

export async function run(ctx) {
  let bot = null;
  let opped = false;
  let home = null;
  let built = null;
  let runInfo = null;
  let maps = null;
  let mobPick = null;
  let mobResult = null;
  let treasure = null;
  let withdraw = null;
  let sold = null;
  const floorNotes = [];

  try {
    await ctx.step(
      "join fugubot1, OP, clear inventory and snapshot home",
      async () => {
        bot = await ctx.bots.join(BOT, 90_000);
        opped = true;
        await rcon(ctx, `op ${BOT}`);
        // Settle a leftover run before clearing, so no previous-run loot can
        // enter the inventory after the baseline snapshot.
        await ensureNoActiveRun(ctx, bot);
        await rcon(ctx, `gamemode survival ${BOT}`);
        await rcon(ctx, `effect clear ${BOT}`);
        await rcon(ctx, `clear ${BOT}`);
        await rcon(ctx, `effect give ${BOT} resistance 1800 4 true`);
        const startDimension = await dimension(ctx);
        if (!/minecraft:overworld/.test(startDimension)) {
          sendCommand(bot, "/raid leave");
          await ctx.sleep(2_000);
          await waitForOverworld(ctx, 30_000);
        }
        home = bot.entity.position.clone();
        const dimensionNow = await dimension(ctx);
        if (await itemPredicate(ctx, RAID_LOOT_PREDICATE)) {
          throw new Error("raid_loot tag present before the run");
        }
        await rcon(ctx, `effect give ${BOT} resistance 1800 4 true`);
        return `home=${home.x.toFixed(1)},${home.y.toFixed(1)},${home.z.toFixed(1)} dimension=${dimensionNow}`;
      },
      180_000
    );

    await ctx.step(
      "rebuild fixed seed and verify Raid P5 built templates/mobSpawns",
      async () => {
        built = await rebuildP5(ctx, bot, SEED);
        ctx.note(`P5 built: ${built.line.slice(0, 420)}`);
        return `templates=${built.templates} mobSpawns=${built.mobSpawns} ${strip(built.line).slice(0, 220)}`;
      },
      300_000
    );

    await ctx.step(
      "start raid and verify ACTIVE, templates=<u>/36 and mobs=<alive>/<planned>",
      async () => {
        runInfo = await startP5Run(ctx, bot, SEED);
        const firstRemaining = numeric(runInfo.active.line, "remainingSec");
        await ctx.sleep(4_000);
        const second = await readStatus(ctx, bot);
        const again = assertP5Status(second, SEED);
        const secondRemaining = numeric(second, "remainingSec");
        if (!(secondRemaining < firstRemaining)) {
          throw new Error(`remainingSec did not fall: ${firstRemaining} -> ${secondRemaining}`);
        }
        ctx.note(`run started: ${runInfo.started.slice(0, 240)}`);
        ctx.note(`P5 status: ${runInfo.active.line.slice(0, 420)}`);
        return `runId=${runInfo.runId} templates=${again.unique}/36 mobs=${again.alive}/${again.planned} remainingSec ${firstRemaining}->${secondRemaining}`;
      },
      240_000
    );

    await ctx.step(
      "read /raid map floors and verify themes, templates, chest tiers, mob archetypes and safe zones",
      async () => {
        const mapBase = await detectMapBase(ctx, bot, SEED);
        maps = [];
        for (let floor = 0; floor < EXPECTED_FLOORS; floor += 1) {
          maps.push(await readFloorMap(ctx, bot, floor, mapBase, SEED));
        }
        let totalMobs = maps.reduce((sum, map) => sum + map.mobs.length, 0);
        if (totalMobs === 0) {
          // Some map implementations only emit mob= lines on the unfiltered
          // map. Fall back to it, then attach the planned spawns per floor.
          const lines = await collect(
            ctx,
            bot,
            "/raid map",
            (line) => line.includes("mob=") && line.includes("archetype="),
            6_000
          );
          const allMobs = lines.map(parseMobLine);
          for (const mob of allMobs) {
            if (maps[mob.floor]) maps[mob.floor].mobs.push(mob);
          }
          totalMobs = allMobs.length;
          ctx.note(`mob map fallback: ${totalMobs} mob lines from unfiltered /raid map`);
        }
        const details = [];
        for (let floor = 0; floor < EXPECTED_FLOORS; floor += 1) {
          const map = maps[floor];
          const info = validateFloorContent(floor, map);
          const templates = new Set(map.cells.map((cell) => cell.template));
          const tiers = [...new Set(map.chests.map((chest) => chest.tier))].join(",");
          details.push(
            `f${floor + 1}:${info.theme} cells=${map.cells.length} templates=${templates.size} ` +
              `chests=${map.chests.length}[${tiers}] mobs=${map.mobs.length} safe=${info.safeCells.size}`
          );
          ctx.note(`floor ${floor + 1} map: ${map.head.slice(0, 240)}`);
          for (const cell of map.cells) ctx.note(`cell ${cell.raw}`);
          for (const mob of map.mobs) ctx.note(`mob ${mob.raw}`);
        }
        if (totalMobs < 1) throw new Error("no mob= lines in any floor map");
        return details.join("; ");
      },
      180_000
    );

    await ctx.step(
      "three themed rooms: shoot 01/02/03 and prove real BlockData props",
      async () => {
        let floorBaseY = null;
        for (let floor = 0; floor < EXPECTED_FLOORS; floor += 1) {
          const map = maps[floor];
          const room = pickLootRoom(map);
          const geo = roomGeometry(room.cell, map.stride);
          const centerX =
            floor * map.floorSepX + room.cell.x * map.stride + geo.mid + 0.5;
          const centerZ = room.cell.z * map.stride + geo.mid + 0.5;
          const target = room.chests[0];
          const yaw = yawTo(centerX, centerZ, target.x + 0.5, target.z + 0.5);
          await tpInRaid(ctx, centerX, target.y, centerZ, yaw, 20);
          await ctx.sleep(900);
          const shotName =
            floor === 0
              ? "floor1-facility"
              : floor === 1
                ? "floor2-archive"
                : "floor3-vault-forge";
          const shot = await capture(ctx, bot, shotName);
          const verified = await verifyThemeContent(
            ctx,
            map,
            room,
            floor,
            floorBaseY
          );
          floorBaseY = verified.baseY;
          floorNotes.push(
            `f${floor + 1} ${THEMES[floor]} ${room.cell.template} at ${room.cell.x},${room.cell.z} ` +
              `prop=${verified.hit.mat}@${verified.hit.x},${verified.hit.y},${verified.hit.z} ` +
              `light=${verified.light.mat} ${shot}`
          );
        }
        return floorNotes.join("; ");
      },
      300_000
    );

    await ctx.step(
      "shoot 04 near a raid mob and kill it for a current-run raid_loot drop",
      async () => {
        mobPick = await pickMob(ctx, maps);
        const position = await shootMobRoom(ctx, bot, mobPick);
        mobResult = await killMobAndCheckLoot(
          ctx,
          bot,
          runInfo.runId,
          mobPick.mob,
          position
        );
        return `${position.shot}; ${mobResult.detail}`;
      },
      180_000
    );

    await ctx.step(
      "treasure chest: tier-locked Items, no LootTable, shoot 05, withdraw one slot",
      async () => {
        const rank = {
          TIER_4_ELITE_VAULT: 4,
          TIER_3_VAULT: 3,
          TIER_2_ARCHIVE: 2,
          TIER_1_FACILITY: 1,
        };
        const candidates = maps.flatMap((map, floor) =>
          map.chests.map((chest) => ({ chest, map, floor }))
        );
        candidates.sort(
          (a, b) =>
            rank[b.chest.tier] - rank[a.chest.tier] ||
            a.floor - b.floor ||
            a.chest.x - b.chest.x ||
            a.chest.z - b.chest.z
        );
        const pick = candidates[0];
        if (!pick) throw new Error("no treasure chest on any floor");
        const chestCell =
          pick.map.cells.find((cell) =>
            sameCell(pick.chest, pick.chest.floor, cell, pick.map.stride, pick.map.floorSepX)
          ) ?? pick.map.cells[0];
        const stand = standNearChest(pick.chest, chestCell, pick.map);
        treasure = { ...pick, stand, chestCell };
        await rcon(ctx, `effect give ${BOT} resistance 900 4 true`);
        await rcon(
          ctx,
          `execute in ${RAID_WORLD} run effect give @e[tag=fugu_raid_mob] minecraft:slowness 60 10 true`
        );
        await tpInRaid(ctx, stand.x, stand.y, stand.z, stand.yaw, 20);
        await ctx.sleep(900);
        const shot = await capture(ctx, bot, "treasure-chest");
        const lootTableReply = await assertNoLootTable(ctx, pick.chest, "P5");
        const fullChest = strip(
          await rcon(
            ctx,
            `execute as ${BOT} at @s run data get block ${pick.chest.x} ${pick.chest.y} ${pick.chest.z}`
          )
        );
        ctx.note(`treasure chest NBT: ${fullChest.slice(0, 700)}`);
        withdraw = await withdrawTreasure(ctx, bot, pick.chest, pick.chest.tier, stand);
        const tags = await assertSlotLootTag(ctx, 0, runInfo.runId, "pre-extract");
        ctx.note(`chest ${pick.chest.tier} ${pick.chest.x},${pick.chest.y},${pick.chest.z} LootTable=${lootTableReply.slice(0, 120) || "(absent)"}`);
        return `${shot}; tier=${pick.chest.tier} item=${withdraw.id} x${withdraw.count} slot=${withdraw.slot} tags=${JSON.stringify(tags)} LootTable=absent`;
      },
      180_000
    );

    await ctx.step(
      "extract on a LODESTONE, verify clean vanilla loot and real /shop sell payout",
      async () => {
        const point =
          treasure.map.extracts.find(
            (entry) => entry.floor === treasure.chest.floor && entry.id === "primary"
          ) ??
          treasure.map.extracts.find((entry) => entry.floor === treasure.chest.floor) ??
          maps.flatMap((map) => map.extracts).find((entry) => entry.floor === treasure.chest.floor);
        if (!point) throw new Error("no extraction point on the treasure floor");
        const room = await extractAt(ctx, bot, point, home, "treasure extract");
        const idle = await waitForRunIdle(ctx, bot, "after extract", 45_000);
        const lootTag = await itemPredicate(ctx, RAID_LOOT_PREDICATE);
        if (lootTag) throw new Error("raid_loot PDC survived extraction");
        const runTag = await itemPredicate(ctx, runIdPredicate(runInfo.runId));
        if (runTag) throw new Error("raid_run_id PDC survived extraction");
        const serverId = await rcon(ctx, `data get entity ${BOT} Inventory[{Slot:0b}].id`);
        const idMatch = /"([^"]+)"/.exec(serverId);
        if (!idMatch || idMatch[1] !== withdraw.id) {
          throw new Error(`extracted hotbar.0 id=${idMatch ? idMatch[1] : "none"} want ${withdraw.id}`);
        }
        const serverCount = parseCountReply(
          await rcon(ctx, `data get entity ${BOT} Inventory[{Slot:0b}].count`)
        );
        if (serverCount !== withdraw.count) {
          throw new Error(`extracted count=${serverCount} want ${withdraw.count} (clean vanilla stack changed)`);
        }
        bot.setQuickBarSlot(0);
        await ctx.sleep(300);
        sold = await sellWithShop(ctx, bot, withdraw.name, serverCount);
        const slotAfter = await rcon(ctx, `data get entity ${BOT} Inventory[{Slot:0b}].id`);
        if (/minecraft:/.test(slotAfter)) {
          throw new Error(`/shop sell left the stack in hotbar.0: ${slotAfter}`);
        }
        const stillHas = await itemPredicate(
          ctx,
          `*[minecraft:custom_data~{PublicBukkitValues:{"fugu_raid:raid_loot":1b}}]`
        );
        if (stillHas) throw new Error("raid_loot PDC still present after /shop sell");
        if (await itemPredicate(ctx, runIdPredicate(runInfo.runId))) {
          throw new Error("raid_run_id PDC still present after /shop sell");
        }
        ctx.note(`sell message: ${sold.line}`);
        ctx.note(`extract: ${room}; run=${field(idle, "run")} point=${point.x},${point.y},${point.z} floor=${point.floor}`);
        return `${point.id}@${point.x},${point.y},${point.z} f${point.floor + 1}; clean item=${withdraw.id} x${serverCount}; sold for +${(sold.total / 100).toFixed(2)} balance ${(sold.beforeBalance / 100).toFixed(2)}->${(sold.afterBalance / 100).toFixed(2)}; ${room}`;
      },
      240_000
    );

    await ctx.step(
      "assert the run is IDLE and fugu_raid has 0 mobs / 0 raid_loot items / 0 arrows",
      async () => {
        const idle = await waitForRunIdle(ctx, bot, "cleanup", 45_000);
        // Entity selectors only see loaded chunks. Load the former mob room and
        // the treasure room in turn before declaring the owned purge complete.
        const spots = [];
        if (mobPick) {
          spots.push({ x: mobPick.mob.x + 0.5, y: mobPick.mob.y, z: mobPick.mob.z + 0.5 });
        }
        if (treasure) {
          spots.push({
            x: treasure.stand.x,
            y: treasure.stand.y,
            z: treasure.stand.z,
          });
        }
        for (const spot of spots) {
          await tpInRaid(ctx, spot.x, spot.y, spot.z, 0, 0);
          await ctx.sleep(1_200);
          await waitForEntityState(ctx, RAID_MOB_SELECTOR, false, 10_000, "raid mobs cleaned");
          await waitForEntityState(ctx, LOOT_ITEM_SELECTOR, false, 10_000, "raid loot cleaned");
          await waitForEntityState(ctx, ARROW_SELECTOR, false, 10_000, "arrows cleaned");
        }
        await waitForEntityState(ctx, RAID_MOB_SELECTOR, false, 25_000, "raid mobs cleaned");
        await waitForEntityState(ctx, LOOT_ITEM_SELECTOR, false, 25_000, "raid loot cleaned");
        await waitForEntityState(ctx, ARROW_SELECTOR, false, 25_000, "arrows cleaned");
        return `run=${field(idle, "run")} runId=${field(idle, "runId")} loaded=${spots.length} rooms; mobs=0 lootItems=0 arrows=0`;
      },
      180_000
    );

    await ctx.step(
      "clean fugubot1 inventory and deop",
      async () => {
        await rcon(ctx, `effect clear ${BOT}`);
        await rcon(ctx, `clear ${BOT}`);
        await rcon(ctx, `gamemode survival ${BOT}`);
        await rcon(ctx, `execute in minecraft:overworld run tp ${BOT} ${tc(home.x, home.y, home.z)}`);
        await ctx.sleep(500);
        const left = await dimension(ctx);
        await rcon(ctx, `deop ${BOT}`);
        opped = false;
        return `cleared; dimension=${left}; ${floorNotes.length} floor rooms checked; ${mobResult ? "mob loot OK" : "mob loot missing"}; ${sold ? `sold +${(sold.total / 100).toFixed(2)}` : "no sale"}`;
      },
      60_000
    );
  } finally {
    if (bot) {
      try {
        if (!/minecraft:overworld/.test(await dimension(ctx))) {
          sendCommand(bot, "/raid leave");
          await ctx.sleep(2_000);
          if (home && !/minecraft:overworld/.test(await dimension(ctx))) {
            await rcon(
              ctx,
              `execute in minecraft:overworld run tp ${BOT} ${tc(home.x, home.y, home.z)}`
            );
            await ctx.sleep(500);
          }
        }
      } catch {
        // best effort only
      }
    }
    if (opped) {
      try {
        await rcon(ctx, `deop ${BOT}`);
      } catch {
        // harness cleanup also deops
      }
    }
    try {
      if (bot) {
        await rcon(ctx, `clear ${BOT}`);
        await rcon(ctx, `effect clear ${BOT}`);
      }
    } catch {
      // best effort only
    }
  }
}
