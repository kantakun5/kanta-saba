// B-130 P3: three floors separated horizontally (X+256), variable room sizes 8..25,
// directional daylight-sensor elevators (1F <-> 2F <-> 3F), top-floor exit, loot chest,
// same-seed rebuild clearing markers on every floor and re-initialising a chest,
// async rebuild with another seed, and leave.
// Screenshots: 01-floor1-entrance, 02-floor1-elevator, 03-floor2-room,
// 04-floor3-exit, 05-loot-chest.

export const budgetMs = 12 * 60 * 1000;

const BOT = "fugubot1";
const SEED = 12345;
const REBUILD_SEED = 54321;
const FLOORS = 3;
const MODULES = 36;
const CELL_STRIDE = 25; // max room size; P3 slot pitch
const SLOT_MID = Math.floor(CELL_STRIDE / 2); // 12: room centre block inside a slot
const FLOOR_SEP_X = 256; // horizontal separation between floors
const SIZE_RANGE = "8-25";
const MIN_ROOM = 8;
const MAX_ROOM = 25;
const FLOOR_Y = 63; // floor block level; interior air starts at Y=64
const ENTRANCE_MAX_X = 128;
const FLOOR1_X = [0, 100];
const FLOOR2_X = [256, 350];
const FLOOR3_X = [512, 610];
const DUNGEON_LOOT = /chests\/simple_dungeon|simple_dungeon\/chests/;
const DIRT = /minecraft:dirt/;
const LOG_FIELDS = [
  "gen",
  "seed",
  "floors",
  "modules",
  "workers",
  "worldPrepareMs",
  "layoutMs",
  "synthMs",
  "batchMs",
  "totalMs",
  "ticks",
  "maxTickMs",
  "avgTickMs",
  "budgetMs",
  "overBudgetTicks",
  "edits",
  "changed",
  "skipped",
  "chests",
  "elevators",
];
// One marker per floor, all outside the module regions but inside the P3 clear
// regions (outer X margin, and above the top-floor ceiling).
const FLOOR_MARKERS = [
  { x: -4, y: FLOOR_Y, z: 8, id: "minecraft:gold_block", label: "1F outer margin" },
  { x: 252, y: FLOOR_Y, z: 8, id: "minecraft:iron_block", label: "2F outer margin" },
  { x: 520, y: 72, z: 8, id: "minecraft:diamond_block", label: "3F above ceiling" },
];
// Air anchors inside cell (0,0) of each floor: teleporting there loads the chunks
// around the matching margin marker without standing in a wall or in the void.
const MARKER_ANCHORS = [
  { x: 0 * FLOOR_SEP_X + SLOT_MID + 0.5, y: 64, z: SLOT_MID + 0.5 },
  { x: 1 * FLOOR_SEP_X + SLOT_MID + 0.5, y: 64, z: SLOT_MID + 0.5 },
  { x: 2 * FLOOR_SEP_X + SLOT_MID + 0.5, y: 64, z: SLOT_MID + 0.5 },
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

function tc(x, y, z, yaw = 0, pitch = 0) {
  return `${x} ${y} ${z} ${yaw} ${pitch}`;
}

async function tpTo(ctx, x, y, z, yaw = 0, pitch = 0) {
  await rcon(ctx, `execute as ${BOT} at @s run tp @s ${tc(x, y, z, yaw, pitch)}`);
}

// Repeated seeds emit an identical "Raid P3 built" line, so wait only for bytes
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

function slotCenterX(floor, cellX) {
  return floor * FLOOR_SEP_X + cellX * CELL_STRIDE + SLOT_MID;
}

function assertXRange(x, [min, max], label) {
  if (!(x >= min && x < max)) {
    throw new Error(`${label}: x=${x.toFixed(1)} not in [${min},${max})`);
  }
}

async function waitForX(ctx, bot, range, timeoutMs, label) {
  const deadline = Date.now() + timeoutMs;
  let x = bot.entity.position.x;
  while (Date.now() < deadline) {
    x = bot.entity.position.x;
    if (x >= range[0] && x < range[1]) return x;
    await ctx.sleep(150);
  }
  throw new Error(`${label}: x=${x.toFixed(1)} not in [${range[0]},${range[1]})`);
}

async function pressElevator(ctx, bot, direction) {
  if (direction === "up") {
    bot.setControlState("jump", true);
    await ctx.sleep(180);
    bot.setControlState("jump", false);
  } else {
    bot.setControlState("sneak", true);
    await ctx.sleep(250);
    bot.setControlState("sneak", false);
  }
}

async function waitForPosition(ctx, bot, predicate, timeoutMs, label) {
  const deadline = Date.now() + timeoutMs;
  let last = bot.entity.position;
  while (Date.now() < deadline) {
    last = bot.entity.position;
    if (predicate(last)) return last;
    await ctx.sleep(200);
  }
  throw new Error(
    `${label}: pos=${last.x.toFixed(1)},${last.y.toFixed(1)},${last.z.toFixed(1)}`
  );
}

function parseCell(line) {
  const floor = /floor=(-?\d+)/.exec(line);
  const cell = /cell=(-?\d+),(-?\d+)/.exec(line);
  const type = /type=([A-Z_]+)/.exec(line);
  const size = /size=(\d+)x(\d+)/.exec(line);
  if (!floor || !cell || !type || !size) throw new Error(`bad cell line: ${line}`);
  return {
    floor: Number(floor[1]),
    x: Number(cell[1]),
    z: Number(cell[2]),
    type: type[1],
    w: Number(size[1]),
    d: Number(size[2]),
    raw: line,
  };
}

function parseElevator(line) {
  const coords = /elevator=(-?\d+),(-?\d+),(-?\d+)/.exec(line);
  const floor = /floor=(-?\d+)/.exec(line);
  if (!coords || !floor) throw new Error(`bad elevator line: ${line}`);
  return {
    x: Number(coords[1]),
    y: Number(coords[2]),
    z: Number(coords[3]),
    floor: Number(floor[1]),
    up: field(line, "up"),
    down: field(line, "down"),
    raw: line,
  };
}

function parseChest(line) {
  const match = /chest=(-?\d+),(-?\d+),(-?\d+)/.exec(line);
  if (!match) throw new Error(`bad chest line: ${line}`);
  const floor = /floor=(-?\d+)/.exec(line);
  if (!floor) throw new Error(`chest without floor: ${line}`);
  const floorIndex = Number(floor[1]);
  if (floorIndex < 0 || floorIndex >= FLOORS) throw new Error(`chest floor: ${line}`);
  const chest = [Number(match[1]), Number(match[2]), Number(match[3])];
  if (!chest.every(Number.isFinite)) throw new Error(`bad chest coords: ${line}`);
  return chest;
}

async function readMap(ctx, bot, seed) {
  const lines = await collect(
    ctx,
    bot,
    "/raid map",
    (line) =>
      line.includes("seed=") ||
      line.includes("cell=") ||
      line.includes("elevator=") ||
      line.includes("chest="),
    2_500
  );
  const head = lines.find(
    (line) => line.includes("seed=") && line.includes("floors=") && line.includes("modules=")
  );
  if (!head) throw new Error(`no map header: ${lines.join(" | ").slice(0, 300)}`);
  requireField(head, "seed", seed, "map");
  requireField(head, "floors", FLOORS, "map");
  requireField(head, "modules", MODULES, "map");
  requireField(head, "floorSepX", FLOOR_SEP_X, "map");
  requireField(head, "sizeRange", SIZE_RANGE, "map");

  const cells = lines.filter((line) => line.includes("cell=")).map(parseCell);
  if (cells.length !== MODULES) {
    throw new Error(`cells=${cells.length}: ${lines.join(" | ").slice(0, 300)}`);
  }
  const perFloor = new Map();
  for (const cell of cells) {
    perFloor.set(cell.floor, (perFloor.get(cell.floor) ?? 0) + 1);
  }
  for (let floor = 0; floor < FLOORS; floor++) {
    if (perFloor.get(floor) !== MODULES / FLOORS) {
      throw new Error(`floor=${floor} cells=${perFloor.get(floor)}: ${lines.join(" | ")}`);
    }
  }
  const sizes = new Set();
  for (const cell of cells) {
    if (cell.w < MIN_ROOM || cell.w > MAX_ROOM || cell.d < MIN_ROOM || cell.d > MAX_ROOM) {
      throw new Error(`size out of ${SIZE_RANGE}: ${cell.raw}`);
    }
    if (field(cell.raw, "links") === null) throw new Error(`cell without links: ${cell.raw}`);
    sizes.add(`${cell.w}x${cell.d}`);
  }
  if (sizes.size < 2) throw new Error(`room sizes not variable: ${[...sizes].join(",")}`);

  const elevators = lines.filter((line) => line.includes("elevator=")).map(parseElevator);
  if (elevators.length !== FLOORS) {
    throw new Error(`elevators=${elevators.length}: ${lines.join(" | ").slice(0, 300)}`);
  }
  for (let floor = 0; floor < FLOORS; floor++) {
    const lift = elevators.find((elevator) => elevator.floor === floor);
    if (!lift) throw new Error(`no elevator on floor=${floor}: ${lines.join(" | ")}`);
    const wantUp = floor < FLOORS - 1 ? "true" : "false";
    const wantDown = floor > 0 ? "true" : "false";
    if (lift.up !== wantUp || lift.down !== wantDown) {
      throw new Error(`elevator direction floor=${floor}: ${lift.raw}`);
    }
  }
  const chests = lines
    .filter((line) => line.includes("chest=") && !line.includes("cell="))
    .map(parseChest);
  if (chests.length < 2) {
    throw new Error(`chests=${chests.length}: ${lines.join(" | ").slice(0, 300)}`);
  }
  return { head, cells, elevators, chests, sizes: [...sizes] };
}

// "/raid map <floor>" takes a 1-based floor and returns only that floor's cells,
// elevator pad, and chests (header stays global). Invalid/out-of-range values are
// rejected by RaidCommand with "階層は 1〜<floors> の数字で指定".
async function readFloorMap(ctx, bot, oneBased, seed) {
  const lines = await collect(
    ctx,
    bot,
    `/raid map ${oneBased}`,
    (line) =>
      line.includes("seed=") ||
      line.includes("cell=") ||
      line.includes("elevator=") ||
      line.includes("chest="),
    2_200
  );
  const head = lines.find(
    (line) => line.includes("seed=") && line.includes("floors=") && line.includes("modules=")
  );
  if (!head) throw new Error(`no floor map header: ${lines.join(" | ").slice(0, 300)}`);
  requireField(head, "seed", seed, "floor map");
  requireField(head, "floors", FLOORS, "floor map");
  requireField(head, "modules", MODULES, "floor map");
  requireField(head, "floorSepX", FLOOR_SEP_X, "floor map");
  requireField(head, "sizeRange", SIZE_RANGE, "floor map");

  const expectedFloor = oneBased - 1;
  const cells = lines.filter((line) => line.includes("cell=")).map(parseCell);
  if (cells.length !== MODULES / FLOORS) {
    throw new Error(
      `/raid map ${oneBased} cells=${cells.length}: ${lines.join(" | ").slice(0, 300)}`
    );
  }
  for (const cell of cells) {
    if (cell.floor !== expectedFloor) throw new Error(`/raid map ${oneBased} leaked ${cell.raw}`);
  }
  const elevators = lines.filter((line) => line.includes("elevator=")).map(parseElevator);
  if (elevators.length < 1) {
    throw new Error(`/raid map ${oneBased} has no elevator line: ${lines.join(" | ")}`);
  }
  for (const lift of elevators) {
    if (lift.floor !== expectedFloor) throw new Error(`/raid map ${oneBased} leaked ${lift.raw}`);
  }
  const chests = lines
    .filter((line) => line.includes("chest=") && !line.includes("cell="))
    .map(parseChest);
  return { cells, elevators, chests };
}

async function assertFloorRejected(ctx, bot, arg) {
  const reply = strip(
    await chat(ctx, bot, `/raid map ${arg}`, (text) => text.includes("階層は"), 20_000)
  );
  const expected = `階層は 1〜${FLOORS} の数字で指定`;
  if (!reply.includes(expected)) throw new Error(`/raid map ${arg}: ${reply}`);
  return reply;
}

// Every raid room floor is DEEPSLATE_TILES, so the block under the bot proves it is
// standing in the raid layout (not the lobby spawn, which can share the same X/Y).
async function assertOnRaidFloor(ctx, timeoutMs, label) {
  const deadline = Date.now() + timeoutMs;
  let reply = "";
  while (Date.now() < deadline) {
    reply = await rcon(
      ctx,
      `execute as ${BOT} at @s if block ~ ~-1 ~ minecraft:deepslate_tiles`
    );
    if (/test passed/i.test(reply)) return true;
    await ctx.sleep(300);
  }
  throw new Error(`${label}: bot is not on the raid floor: ${reply}`);
}

async function assertChestLoot(ctx, chest, label) {
  const [x, y, z] = chest;
  await tpTo(ctx, x + 0.5, y, z + 2.5, 180, 20);
  await ctx.sleep(700);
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
  requireField(status, "loaded", "true", "status");
  requireField(status, "state", "READY", "status");
  requireField(status, "built", "true", "status");
  requireField(status, "buildingSeed", "none", "status");
  requireField(status, "seed", seed, "status");
  requireField(status, "floors", FLOORS, "status");
  requireField(status, "modules", MODULES, "status");
  requireField(status, "elevators", FLOORS, "status");
  requireField(status, "floorSepX", FLOOR_SEP_X, "status");
  requireField(status, "sizeRange", SIZE_RANGE, "status");
  requireField(status, "budgetMs", "3.00", "status");
  if (field(status, "world") === null) throw new Error(`status world: ${status}`);
  // Cell format is <floor>:<cellX>,<cellZ> (RaidWorldService.formatCell).
  const entrance = /(\d+):(\d+),(\d+)/.exec(field(status, "entrance") ?? "");
  const exit = /(\d+):(\d+),(\d+)/.exec(field(status, "exit") ?? "");
  if (!entrance || Number(entrance[1]) !== 0) {
    throw new Error(`status entrance: ${status}`);
  }
  if (!exit || Number(exit[1]) !== FLOORS - 1) {
    throw new Error(`status exit: ${status}`);
  }
  if (!(numeric(status, "players") >= 1)) throw new Error(`status players: ${status}`);
  if (!(numeric(status, "chests") >= 2)) throw new Error(`status chests: ${status}`);
  for (const key of ["ticks", "workers", "synthMs", "batchMs", "maxTickMs", "overBudgetTicks"]) {
    if (numeric(status, key) === null) throw new Error(`status ${key}: ${status}`);
  }
  return status;
}

function assertLogLine(line, seed) {
  if (!line.includes("Raid P3 built")) throw new Error(`metric line: ${line}`);
  requireField(line, "seed", seed, "metric");
  requireField(line, "floors", FLOORS, "metric");
  requireField(line, "modules", MODULES, "metric");
  requireField(line, "elevators", FLOORS, "metric");
  requireField(line, "budgetMs", "3.00", "metric");
  for (const key of LOG_FIELDS) {
    if (field(line, key) === null) throw new Error(`metric ${key} missing: ${line}`);
  }
  if (!(numeric(line, "workers") >= 1)) throw new Error(`metric workers: ${line}`);
  if (!(numeric(line, "chests") >= 2)) throw new Error(`metric chests: ${line}`);
  if (!(numeric(line, "ticks") >= 1)) throw new Error(`metric ticks: ${line}`);
}

async function armRebuild(ctx, bot, seed) {
  const started = ctx.bots.waitMessage(
    bot,
    (text) => text.includes("再生成を開始") || text.includes(`seed=${seed}`),
    30_000
  );
  let startedError = null;
  const startedSafe = started.catch((err) => {
    startedError = err;
    return null;
  });
  const logWait = waitForNewLog(
    ctx,
    new RegExp(`Raid P3 built[^\\r\\n]*seed=${seed}[^\\r\\n]*`),
    60_000
  );
  logWait.catch(() => {});
  bot.chat(`/raid rebuild ${seed}`);
  const first = await Promise.race([startedSafe, logWait.then(() => "log", () => null)]);
  if (!first) throw new Error(`rebuild start seed=${seed}: ${startedError}`);
  return logWait;
}

export async function run(ctx) {
  let bot = null;
  let opped = false;
  let start = null;
  let firstChest = null;
  let map = null;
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
      "enter P3 multifloor layout",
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
            text.includes("レイドP3") &&
            text.includes("移動しました") &&
            text.includes(`seed=${SEED}`) &&
            text.includes(`modules=${MODULES}`),
          60_000
        );
        let finishedError = null;
        const finishedSafe = finished.catch((err) => {
          finishedError = err;
          return null;
        });
        // [^\r\n]* keeps the whole metric line; waitFor resolves with the match only.
        const logWait = waitForNewLog(
          ctx,
          /Raid P3 built[^\r\n]*seed=12345[^\r\n]*/,
          60_000
        );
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
        const at = bot.entity.position;
        assertXRange(at.x, [0, ENTRANCE_MAX_X], "auto teleport entrance");
        await assertOnRaidFloor(ctx, 8_000, "auto teleport entrance");
        ctx.note(`p3 generated: ${logLine.slice(0, 320)}`);
        return `notice=${strip(preview).slice(0, 40)} done=${strip(done).slice(0, 90)} moved=${moved.toFixed(1)}`;
      },
      150_000
    );

    await ctx.step(
      "check status, metrics and variable map",
      async () => {
        const status = await assertStatus(ctx, bot, SEED);
        ctx.note(`p3 status: ${status.slice(0, 420)}`);
        const metrics = (
          await collect(ctx, bot, "/raid metrics", (line) => line.includes("Raid P3 built"))
        ).join(" ");
        if (!metrics) throw new Error("metrics=none");
        assertLogLine(metrics, SEED);
        map = await readMap(ctx, bot, SEED);
        const floorCounts = Array.from({ length: FLOORS }, (_, floor) => {
          return `f${floor}=${map.cells.filter((cell) => cell.floor === floor).length}`;
        });
        const liftInfo = map.elevators
          .map((elevator) => `f${elevator.floor}@${elevator.x},${elevator.y},${elevator.z}`)
          .join(" ");
        return `status ok; metrics ok; cells=${map.cells.length} ${floorCounts.join(" ")} elevators=[${liftInfo}] chests=${map.chests.length} sizes=${map.sizes.join(",")}`;
      },
      120_000
    );

    await ctx.step(
      "map floor filter (1-based) and invalid floor rejection",
      async () => {
        const floor1 = await readFloorMap(ctx, bot, 1, SEED);
        const rejected99 = await assertFloorRejected(ctx, bot, "99");
        const rejectedAbc = await assertFloorRejected(ctx, bot, "abc");
        const status = await assertStatus(ctx, bot, SEED);
        return `map 1 -> cells=${floor1.cells.length} floor=0 elevators=${floor1.elevators.length}; 99/abc rejected (${rejected99}/${rejectedAbc}); seed=${field(status, "seed")}`;
      },
      90_000
    );

    await ctx.step(
      "reject invalid seed",
      async () => {
        const reply = await chat(
          ctx,
          bot,
          "/raid test abc",
          (text) => text.includes("seedは数字で指定"),
          20_000
        );
        if (!reply.includes("seedは数字で指定")) throw new Error(`invalid seed: ${reply}`);
        const status = await assertStatus(ctx, bot, SEED);
        return `rejected; still seed=${field(status, "seed")} state=${field(status, "state")}`;
      },
      60_000
    );

    await ctx.step(
      "1F entrance and 1F elevator, downward refused",
      async () => {
        const at = bot.entity.position;
        assertXRange(at.x, [0, ENTRANCE_MAX_X], "1F entrance");
        if (at.y < 60 || at.y > 70) throw new Error(`entrance y=${at.y.toFixed(1)}`);
        if (!map) throw new Error("map missing");
        await ctx.shot(bot, "01-floor1-entrance");
        const lift = map.elevators.find((elevator) => elevator.floor === 0);
        if (!lift) throw new Error("no floor=0 elevator");
        await tpTo(ctx, lift.x + 0.5, lift.y, lift.z + 0.5, 0, 10);
        await ctx.sleep(700);
        await blockIs(ctx, { x: lift.x, y: lift.y, z: lift.z, id: "minecraft:daylight_detector" });
        await ctx.shot(bot, "02-floor1-elevator");
        const before = bot.entity.position.clone();
        await pressElevator(ctx, bot, "down");
        await ctx.sleep(1_300);
        const here = bot.entity.position;
        assertXRange(here.x, [0, ENTRANCE_MAX_X], "1F down refused");
        const moved = distance(here, before);
        if (moved > 6) throw new Error(`1F down moved ${moved.toFixed(1)}`);
        return `entrance x=${at.x.toFixed(1)}; 1F sensor=${lift.x},${lift.y},${lift.z}; down refused (moved=${moved.toFixed(1)})`;
      },
      90_000
    );

    await ctx.step(
      "elevator up 1F -> 2F -> 3F, top floor upward refused",
      async () => {
        await pressElevator(ctx, bot, "up");
        await ctx.sleep(1_400);
        const x2 = await waitForX(ctx, bot, FLOOR2_X, 4_000, "1F->2F");
        await ctx.shot(bot, "03-floor2-room");
        await ctx.sleep(1_300);
        await pressElevator(ctx, bot, "up");
        await ctx.sleep(1_400);
        const x3 = await waitForX(ctx, bot, FLOOR3_X, 4_000, "2F->3F");
        await ctx.sleep(1_300);
        const before = bot.entity.position.clone();
        await pressElevator(ctx, bot, "up");
        await ctx.sleep(1_300);
        const here = bot.entity.position;
        if (here.x < FLOOR3_X[0]) {
          throw new Error(`3F up accepted: x=${here.x.toFixed(1)}`);
        }
        const moved = distance(here, before);
        if (moved > 3) throw new Error(`3F up moved ${moved.toFixed(1)}`);
        return `2F x=${x2.toFixed(1)} 3F x=${x3.toFixed(1)}; top up refused (moved=${moved.toFixed(1)})`;
      },
      90_000
    );

    await ctx.step(
      "elevator down 3F -> 2F -> 1F",
      async () => {
        await ctx.sleep(1_300);
        await pressElevator(ctx, bot, "down");
        await ctx.sleep(1_400);
        const x2 = await waitForX(ctx, bot, FLOOR2_X, 4_000, "3F->2F");
        await ctx.sleep(1_300);
        await pressElevator(ctx, bot, "down");
        await ctx.sleep(1_400);
        const x1 = await waitForX(ctx, bot, FLOOR1_X, 4_000, "2F->1F");
        return `2F x=${x2.toFixed(1)} 1F x=${x1.toFixed(1)}`;
      },
      90_000
    );

    await ctx.step(
      "3F exit and loot chest",
      async () => {
        if (!map) throw new Error("map missing");
        const exitCell = map.cells.find(
          (cell) => cell.floor === FLOORS - 1 && cell.type === "EXIT"
        );
        if (!exitCell) throw new Error("no EXIT cell on the top floor");
        const exitX = slotCenterX(exitCell.floor, exitCell.x);
        const exitZ = exitCell.z * CELL_STRIDE + SLOT_MID;
        await tpTo(ctx, exitX + 0.5, 65, exitZ + 0.5, 180, 20);
        await ctx.sleep(700);
        await blockIs(ctx, { x: exitX, y: 64, z: exitZ, id: "minecraft:lodestone" });
        await ctx.shot(bot, "04-floor3-exit");
        firstChest = map.chests[0];
        const loot = await assertChestLoot(ctx, firstChest, "loot");
        await ctx.shot(bot, "05-loot-chest");
        return `exit floor=${exitCell.floor} cell=${exitCell.x},${exitCell.z} at ${exitX},${exitZ}; ${loot}`;
      },
      90_000
    );

    await ctx.step(
      "same-seed rebuild clears multi-floor markers and resets chest",
      async () => {
        if (!firstChest) throw new Error("chest coordinate missing");
        const before = await assertStatus(ctx, bot, SEED);
        if (!(numeric(before, "players") >= 1)) throw new Error(`not in raid: ${before}`);
        // Plant one distinct block per floor, proving every floor's clear region runs.
        for (let i = 0; i < FLOOR_MARKERS.length; i++) {
          const marker = FLOOR_MARKERS[i];
          const anchor = MARKER_ANCHORS[i];
          await tpTo(ctx, anchor.x, anchor.y, anchor.z, 0, 0);
          await ctx.sleep(900);
          await blockIs(ctx, { ...marker, id: "minecraft:air" });
          await setMarker(ctx, marker);
          await blockIs(ctx, marker);
        }
        const [cx, cy, cz] = firstChest;
        // Keep the existing chest block entity: drop its loot table, then fill a slot.
        await tpTo(ctx, cx + 0.5, cy, cz + 2.5, 180, 20);
        await ctx.sleep(700);
        await rcon(ctx, `execute as ${BOT} at @s run data remove block ${cx} ${cy} ${cz} LootTable`);
        await rcon(
          ctx,
          `execute as ${BOT} at @s run item replace block ${cx} ${cy} ${cz} container.0 with minecraft:dirt 1`
        );
        const preparedLoot = await chestField(ctx, firstChest, "LootTable");
        if (DUNGEON_LOOT.test(preparedLoot)) {
          throw new Error(`chest still has a loot table: ${preparedLoot.slice(0, 200)}`);
        }
        const preparedDirt = await chestField(ctx, firstChest, "Items[0].id");
        if (!DIRT.test(preparedDirt)) {
          throw new Error(`chest has no dirt: ${preparedDirt.slice(0, 200)}`);
        }
        const logLine = await armRebuild(ctx, bot, SEED);
        assertLogLine(logLine, SEED);
        // The players in the raid are pulled back to the 1F entrance on completion.
        await waitForPosition(
          ctx,
          bot,
          (pos) => pos.x >= 0 && pos.x < ENTRANCE_MAX_X && pos.y >= 59 && pos.y <= 70,
          12_000,
          "bot returned to 1F entrance"
        );
        const returned = bot.entity.position.clone();
        await assertOnRaidFloor(ctx, 10_000, "bot returned to 1F entrance");
        const after = await assertStatus(ctx, bot, SEED);
        // Markers live on other floors: teleport into each floor to load its chunks.
        for (let i = 0; i < FLOOR_MARKERS.length; i++) {
          const marker = FLOOR_MARKERS[i];
          const anchor = MARKER_ANCHORS[i];
          await tpTo(ctx, anchor.x, anchor.y, anchor.z, 0, 0);
          await ctx.sleep(900);
          await blockIs(ctx, { ...marker, id: "minecraft:air" });
        }
        await tpTo(ctx, cx + 0.5, cy, cz + 2.5, 180, 20);
        await ctx.sleep(700);
        const restoredLoot = await chestField(ctx, firstChest, "LootTable");
        if (!DUNGEON_LOOT.test(restoredLoot)) {
          throw new Error(`chest not re-initialised: ${restoredLoot.slice(0, 200)}`);
        }
        const restoredDirt = await chestField(ctx, firstChest, "Items[0].id");
        if (DIRT.test(restoredDirt)) {
          throw new Error(`chest dirt not cleared: ${restoredDirt.slice(0, 200)}`);
        }
        ctx.note(`p3 same-seed rebuild: ${logLine.slice(0, 320)}`);
        return `3 markers cleared; chest restored (dirt cleared); entrance=(${returned.x.toFixed(1)},${returned.y.toFixed(1)},${returned.z.toFixed(1)}) players=${field(after, "players")}`;
      },
      180_000
    );

    await ctx.step(
      "async rebuild with different seed",
      async () => {
        const logLine = await armRebuild(ctx, bot, REBUILD_SEED);
        assertLogLine(logLine, REBUILD_SEED);
        await ctx.sleep(900);
        const status = await assertStatus(ctx, bot, REBUILD_SEED);
        const next = await readMap(ctx, bot, REBUILD_SEED);
        firstChest = next.chests[0];
        const loot = await assertChestLoot(ctx, firstChest, "rebuilt-loot");
        ctx.note(`p3 rebuilt: ${logLine.slice(0, 320)}`);
        return `status ok (seed=${field(status, "seed")} floors=${field(status, "floors")} modules=${field(status, "modules")}); cells=${next.cells.length} chests=${next.chests.length} ${loot}`;
      },
      150_000
    );

    await ctx.step(
      "leave raid",
      async () => {
        const reply = await chat(
          ctx,
          bot,
          "/raid leave",
          (text) => text.includes("戻り") || text.includes("レイド"),
          20_000
        );
        await ctx.sleep(1_000);
        if (!reply.includes("戻り")) throw new Error(`leave: ${reply}`);
        const back = start ? distance(bot.entity.position, start) : 0;
        if (start && back > 8) throw new Error(`did not return: ${back.toFixed(1)}`);
        return `return distance=${back.toFixed(1)}`;
      },
      45_000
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
