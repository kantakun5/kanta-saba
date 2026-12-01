// B-130 P2 (v2): async generation (worker synth + tick-budget placement), auto teleport,
// status/metrics contract, invalid-seed rejection, same-seed rebuild re-initialisation,
// async rebuild by seed, and leave. Screenshots are named by the scenario (raidmap-p2-batch).

export const budgetMs = 12 * 60 * 1000;

const BOT = "fugubot1";
const SEED = 12345;
const REBUILD_SEED = 54321;
const MODULE_SIZE = 16; // P2 keeps the fixed 16x16 modules.
const DUNGEON_LOOT = /simple_dungeon|chests\//;
const DIRT = /minecraft:dirt/;
// Representative P1 clear bounds: outer x margins and floor/ceiling margins.
// Each point doubles as a marker with a distinct block for the rebuild check.
const CLEAR_MARGINS = [
  { x: -4, y: 63, z: 8, id: "minecraft:gold_block" },
  { x: -1, y: 65, z: 8, id: "minecraft:iron_block" },
  { x: 8, y: 59, z: 8, id: "minecraft:emerald_block" },
  { x: 8, y: 72, z: 8, id: "minecraft:diamond_block" },
];
const LOG_FIELDS = [
  "workers",
  "worldPrepareMs",
  "synthMs",
  "batchMs",
  "ticks",
  "maxTickMs",
  "budgetMs",
  "overBudgetTicks",
  "chests",
];

async function rcon(ctx, command) {
  return String(await ctx.rcon.command(command));
}

function strip(text) {
  return String(text ?? "").replace(/§./g, "").trim();
}

async function chat(ctx, bot, command, predicate, timeoutMs = 15_000) {
  const heard = ctx.bots.waitMessage(bot, (text) => predicate(strip(text)), timeoutMs);
  heard.catch(() => {});
  bot.chat(command);
  return heard;
}

async function collect(ctx, bot, command, predicate, waitMs = 1_500) {
  const lines = [];
  const listener = (text) => {
    const clean = strip(text);
    if (predicate(clean)) lines.push(clean);
  };
  bot.on("messagestr", listener);
  try {
    bot.chat(command);
    await ctx.sleep(waitMs);
  } finally {
    bot.removeListener("messagestr", listener);
  }
  return lines;
}

function field(line, key) {
  const match = new RegExp(`${key}=([^\\s]+)`).exec(String(line ?? ""));
  return match ? match[1] : null;
}

function numeric(line, key) {
  const value = field(line, key);
  return value !== null && /^-?\d+(\.\d+)?$/.test(value) ? Number(value) : null;
}

function requireField(line, key, expected, label) {
  const actual = field(line, key);
  if (actual !== String(expected)) {
    throw new Error(`${label} ${key}=${actual} (want ${expected}): ${line}`);
  }
}

function distance(a, b) {
  return Math.hypot(a.x - b.x, a.y - b.y, a.z - b.z);
}

// Repeated seeds emit an identical "Raid P2 built" line, so wait only for bytes
// appended after the snapshot. waitForSince returns { text }, waitFor a string.
async function waitForNewLog(ctx, regex, timeoutMs) {
  const from = typeof ctx.log.length === "function" ? ctx.log.length() : 0;
  if (typeof ctx.log.waitForSince === "function" && from > 0) {
    const found = await ctx.log.waitForSince(regex, timeoutMs, from);
    return found.text;
  }
  return String(await ctx.log.waitFor(regex, timeoutMs));
}

async function blockIs(ctx, block) {
  const reply = await rcon(
    ctx,
    `execute as ${BOT} at @s if block ${block.x} ${block.y} ${block.z} ${block.id}`
  );
  if (!/test passed/i.test(reply)) {
    throw new Error(`block ${block.x},${block.y},${block.z} is not ${block.id}: ${reply}`);
  }
}

async function setMarker(ctx, block) {
  await rcon(
    ctx,
    `execute as ${BOT} at @s run setblock ${block.x} ${block.y} ${block.z} ${block.id}`
  );
}

// Leaf paths only: full block data is folded to "..." by data get (LIVE-TEST.md pitfall).
async function chestField(ctx, chest, path) {
  const [x, y, z] = chest;
  return rcon(ctx, `execute as ${BOT} at @s run data get block ${x} ${y} ${z} ${path}`);
}

async function assertClearMargins(ctx, label) {
  for (const point of CLEAR_MARGINS) {
    await blockIs(ctx, { ...point, id: "minecraft:air" });
  }
  return `clear margins air (${label})`;
}

async function readMap(ctx, bot, seed) {
  const lines = await collect(
    ctx,
    bot,
    "/raid map",
    (line) => line.includes("seed=") || line.includes("cell=") || line.includes("chest=")
  );
  const cells = lines.filter((line) => line.includes("cell="));
  const chests = lines
    .filter((line) => line.includes("chest="))
    .map((line) => field(line, "chest").split(",").map(Number));
  if (cells.length !== 12) {
    throw new Error(`cells=${cells.length}: ${lines.join(" | ").slice(0, 300)}`);
  }
  if (chests.length < 1) throw new Error(`no chest in map: ${lines.join(" | ").slice(0, 300)}`);
  for (const chest of chests) {
    if (chest.length !== 3 || !chest.every(Number.isFinite)) {
      throw new Error(`bad chest ${chest.join(",")}`);
    }
  }
  const head = lines.find((line) => line.includes("seed="));
  if (field(head, "seed") !== String(seed)) throw new Error(`map seed: ${head}`);
  return { cells: cells.length, chests };
}

async function assertChest(ctx, bot, chest, label) {
  const [x, y, z] = chest;
  await rcon(ctx, `execute as ${BOT} at @s run tp @s ${x + 0.5} ${y} ${z + 2.5} 180 20`);
  await ctx.sleep(600);
  const loot = await chestField(ctx, chest, "LootTable");
  if (!DUNGEON_LOOT.test(loot)) {
    throw new Error(`${label} chest ${x},${y},${z} has no dungeon loot table: ${loot.slice(0, 200)}`);
  }
  return `chest=${x},${y},${z}`;
}

async function assertStatus(ctx, bot, seed) {
  const status = (
    await collect(
      ctx,
      bot,
      "/raid status",
      (line) => line.includes("state=") && line.includes("modules=")
    )
  ).join(" ");
  requireField(status, "state", "READY", "status");
  requireField(status, "built", "true", "status");
  requireField(status, "seed", seed, "status");
  requireField(status, "modules", "12", "status");
  requireField(status, "buildingSeed", "none", "status");
  requireField(status, "budgetMs", "3.00", "status");
  for (const key of ["chests", "ticks", "workers", "players"]) {
    if (!(numeric(status, key) >= 1)) throw new Error(`status ${key}: ${status}`);
  }
  if (numeric(status, "maxTickMs") === null) throw new Error(`status maxTickMs: ${status}`);
  if (numeric(status, "overBudgetTicks") === null) {
    throw new Error(`status overBudgetTicks: ${status}`);
  }
  return status;
}

function assertLogLine(line, seed) {
  if (!line.includes("Raid P2 built") || !line.includes(`seed=${seed}`)) {
    throw new Error(`metric line: ${line}`);
  }
  for (const key of LOG_FIELDS) {
    if (field(line, key) === null) throw new Error(`metric ${key} missing: ${line}`);
  }
  if (!(numeric(line, "workers") >= 1)) throw new Error(`metric workers: ${line}`);
  if (!(numeric(line, "modules") === 12)) throw new Error(`metric modules: ${line}`);
  for (const key of [
    "worldPrepareMs",
    "synthMs",
    "batchMs",
    "ticks",
    "maxTickMs",
    "budgetMs",
    "overBudgetTicks",
    "chests",
  ]) {
    if (numeric(line, key) === null) throw new Error(`metric ${key}: ${line}`);
  }
}

function entranceCell(status) {
  const [ex, ez] = String(field(status, "entrance") ?? "").split(",").map(Number);
  if (!Number.isFinite(ex) || !Number.isFinite(ez)) {
    throw new Error(`status entrance: ${status}`);
  }
  return { x: ex, z: ez };
}

// Entrance cell center in block coords (cellCenter in RaidWorldService).
function entrancePoint(status, y) {
  const cell = entranceCell(status);
  return { x: cell.x * MODULE_SIZE + 8.5, y, z: cell.z * MODULE_SIZE + 8.5 };
}

async function waitForPosition(ctx, bot, target, tolerance, timeoutMs) {
  const deadline = Date.now() + timeoutMs;
  let last = Number.POSITIVE_INFINITY;
  while (Date.now() < deadline) {
    last = distance(bot.entity.position, target);
    if (last <= tolerance) return last;
    await ctx.sleep(200);
  }
  throw new Error(`not at entrance: ${last.toFixed(1)}`);
}

export async function run(ctx) {
  let bot = null;
  let opped = false;
  let start = null;
  let firstChest = null;
  try {
    await ctx.step(
      "join bot",
      async () => {
        bot = await ctx.bots.join(BOT, 90_000);
        return `${BOT} joined`;
      },
      120_000
    );

    await ctx.step(
      "enter P2 async layout",
      async () => {
        opped = true;
        await rcon(ctx, `op ${BOT}`);
        await rcon(ctx, `gamemode survival ${BOT}`);
        await rcon(ctx, `effect clear ${BOT}`);
        await rcon(ctx, `effect give ${BOT} resistance 300 4 true`);
        start = bot.entity.position.clone();
        // Arm both listeners before the command so neither message is missed.
        const waiting = ctx.bots.waitMessage(bot, (text) => text.includes("生成中"), 30_000);
        const finished = ctx.bots.waitMessage(
          bot,
          (text) =>
            text.includes("レイドP2") &&
            text.includes(`seed=${SEED}`) &&
            text.includes("modules=12"),
          30_000
        );
        let finishedError = null;
        const finishedSafe = finished.catch((err) => {
          finishedError = err;
          return null;
        });
        // [^\r\n]* keeps the whole metric line; waitFor resolves with the match only.
        const logWait = waitForNewLog(ctx, /Raid P2 built[^\r\n]*seed=12345[^\r\n]*/, 30_000);
        logWait.catch(() => {});
        bot.chat(`/raid test ${SEED}`);
        const preview = await Promise.race([waiting.catch(() => null), finishedSafe]);
        if (!preview) throw new Error("no generation message within 30s");
        const done = await finishedSafe;
        if (!done) throw new Error(`teleport message: ${finishedError}`);
        const logLine = await logWait;
        assertLogLine(logLine, SEED);
        await ctx.sleep(800);
        const moved = start ? distance(bot.entity.position, start) : 0;
        if (start && moved < 1) throw new Error("no auto teleport after generation");
        ctx.note(`p2 generated: ${logLine.slice(0, 260)}`);
        return `notice=${preview.slice(0, 40)} done=${done.slice(0, 80)}`;
      },
      90_000
    );

    await ctx.step(
      "check status and metrics",
      async () => {
        const status = await assertStatus(ctx, bot, SEED);
        const metrics = (
          await collect(ctx, bot, "/raid metrics", (line) => line.includes("Raid P2 built"))
        ).join(" ");
        if (!metrics) throw new Error("metrics=none");
        assertLogLine(metrics, SEED);
        ctx.note(`p2 status: ${status.slice(0, 320)}`);
        return `status ok; metrics ok (${metrics.slice(0, 160)})`;
      },
      60_000
    );

    await ctx.step(
      "outer margins cleared",
      async () => {
        await assertClearMargins(ctx, "initial build");
        return "outer/upper/lower margins air";
      },
      45_000
    );

    await ctx.step(
      "reject invalid seed",
      async () => {
        const reply = await chat(ctx, bot, "/raid test abc", (text) =>
          text.includes("seedは数字で指定")
        );
        if (!reply.includes("seedは数字で指定")) throw new Error(`invalid seed: ${reply}`);
        const status = await assertStatus(ctx, bot, SEED);
        ctx.note(`invalid seed rejected: ${reply.slice(0, 80)}`);
        return `rejected; still seed=${field(status, "seed")} state=${field(status, "state")}`;
      },
      45_000
    );

    await ctx.step(
      "map and screenshots",
      async () => {
        const map = await readMap(ctx, bot, SEED);
        firstChest = map.chests[0];
        await rcon(ctx, `execute as ${BOT} at @s run tp @s ~ ~ ~ 0 0`);
        await ctx.sleep(400);
        await ctx.shot(bot, "entrance");
        await rcon(ctx, `execute as ${BOT} at @s run tp @s 40.5 65 54.5 180 15`);
        await ctx.sleep(400);
        await ctx.shot(bot, "exit");
        const loot = await assertChest(ctx, bot, firstChest, "loot");
        await ctx.shot(bot, "loot");
        return `cells=${map.cells} chests=${map.chests.length} ${loot}`;
      },
      90_000
    );

    await ctx.step(
      "same-seed rebuild re-initialises chest",
      async () => {
        if (!firstChest) throw new Error("chest coordinate missing");
        const before = await assertStatus(ctx, bot, SEED);
        if (!(numeric(before, "players") >= 1)) throw new Error(`not in raid: ${before}`);
        const cell = entranceCell(before);
        const floorTop = firstChest[1] + 1;
        const marker = {
          x: cell.x * MODULE_SIZE + 8,
          y: floorTop,
          z: cell.z * MODULE_SIZE + 6,
          id: "minecraft:gold_block",
        };
        const [cx, cy, cz] = firstChest;
        // P1 clear bounds must be re-cleared on every rebuild: plant one distinct
        // block per margin point and prove it is there before the rebuild.
        for (const point of CLEAR_MARGINS) {
          await setMarker(ctx, point);
        }
        await setMarker(ctx, marker);
        for (const point of CLEAR_MARGINS) {
          await blockIs(ctx, point);
        }
        // Keep the existing chest block entity: drop its loot table, then fill a slot.
        await rcon(
          ctx,
          `execute as ${BOT} at @s run data remove block ${cx} ${cy} ${cz} LootTable`
        );
        await rcon(
          ctx,
          `execute as ${BOT} at @s run item replace block ${cx} ${cy} ${cz} container.0 with minecraft:dirt 1`
        );
        await blockIs(ctx, marker);
        const preparedLoot = await chestField(ctx, firstChest, "LootTable");
        if (DUNGEON_LOOT.test(preparedLoot)) {
          throw new Error(`chest still has a loot table: ${preparedLoot.slice(0, 200)}`);
        }
        const preparedDirt = await chestField(ctx, firstChest, "Items[0].id");
        if (!DIRT.test(preparedDirt)) {
          throw new Error(`chest has no dirt: ${preparedDirt.slice(0, 200)}`);
        }
        const started = ctx.bots.waitMessage(
          bot,
          (text) => text.includes("再生成を開始"),
          30_000
        );
        let startedError = null;
        const startedSafe = started.catch((err) => {
          startedError = err;
          return null;
        });
        const logWait = waitForNewLog(ctx, /Raid P2 built[^\r\n]*seed=12345[^\r\n]*/, 30_000);
        logWait.catch(() => {});
        bot.chat(`/raid rebuild ${SEED}`);
        const first = await Promise.race([startedSafe, logWait.then(() => "log", () => null)]);
        if (!first) throw new Error(`same-seed rebuild start: ${startedError}`);
        const logLine = await logWait;
        assertLogLine(logLine, SEED);
        const after = await assertStatus(ctx, bot, SEED);
        const at = await waitForPosition(ctx, bot, entrancePoint(after, floorTop), 2.5, 10_000);
        await blockIs(ctx, { ...marker, id: "minecraft:air" });
        await assertClearMargins(ctx, "after same-seed rebuild");
        const restoredLoot = await chestField(ctx, firstChest, "LootTable");
        if (!DUNGEON_LOOT.test(restoredLoot)) {
          throw new Error(`chest not re-initialised: ${restoredLoot.slice(0, 200)}`);
        }
        const restoredDirt = await chestField(ctx, firstChest, "Items[0].id");
        if (DIRT.test(restoredDirt)) {
          throw new Error(`chest dirt not cleared: ${restoredDirt.slice(0, 200)}`);
        }
        ctx.note(`same-seed rebuild: ${logLine.slice(0, 260)}`);
        return `5 markers cleared; chest restored (dirt cleared); entrance distance=${at.toFixed(1)}`;
      },
      120_000
    );

    await ctx.step(
      "async rebuild with different seed",
      async () => {
        const started = ctx.bots.waitMessage(
          bot,
          (text) => text.includes("再生成を開始") || text.includes(`seed=${REBUILD_SEED}`),
          30_000
        );
        let startedError = null;
        const startedSafe = started.catch((err) => {
          startedError = err;
          return null;
        });
        const logWait = waitForNewLog(
          ctx,
          /Raid P2 built[^\r\n]*seed=54321[^\r\n]*/,
          30_000
        );
        logWait.catch(() => {});
        bot.chat(`/raid rebuild ${REBUILD_SEED}`);
        const first = await Promise.race([startedSafe, logWait.then(() => "log", () => null)]);
        if (!first) throw new Error(`rebuild start: ${startedError}`);
        const logLine = await logWait;
        assertLogLine(logLine, REBUILD_SEED);
        const status = await assertStatus(ctx, bot, REBUILD_SEED);
        const map = await readMap(ctx, bot, REBUILD_SEED);
        const loot = await assertChest(ctx, bot, map.chests[0], "rebuilt-loot");
        await ctx.shot(bot, "rebuilt-loot");
        ctx.note(`p2 rebuilt: ${logLine.slice(0, 260)}`);
        return `status ok; cells=${map.cells} chests=${map.chests.length} ${loot}`;
      },
      90_000
    );

    await ctx.step(
      "leave raid",
      async () => {
        const reply = await chat(
          ctx,
          bot,
          "/raid leave",
          (text) => text.includes("戻り") || text.includes("レイド")
        );
        await ctx.sleep(1_000);
        if (!reply.includes("戻り")) throw new Error(`leave: ${reply}`);
        const back = start ? distance(bot.entity.position, start) : 0;
        if (start && back > 8) throw new Error(`did not return: ${back.toFixed(1)}`);
        return `return distance=${back.toFixed(1)}`;
      },
      30_000
    );

    await ctx.step(
      "cleanup",
      async () => {
        await rcon(ctx, `deop ${BOT}`);
        opped = false;
        return "deop";
      },
      20_000
    );
  } finally {
    if (opped) {
      try {
        await rcon(ctx, `deop ${BOT}`);
      } catch {
        // harness cleanup also deops
      }
    }
  }
}
