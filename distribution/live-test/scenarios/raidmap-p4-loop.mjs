// B-130 P4 v2: raid loop, two extraction points, cancelled-death loss,
// timeout 50% keep, and FuguBags / FuguAuction / DeathKeep isolation.
//
// Flow:
//   1. Give fugubot1 self gear (diamond_sword + cooked_beef +
//      vanishing_curse iron_helmet) and a real FuguBag (/bag give), then
//      snapshot the inventory as the self-gear baseline.
//   2. /raid start 12345 -> state=READY, run=ACTIVE, extracts=2, remainingSec falls.
//      /raid map gives primary (top floor) and secondary (2F) extract points and chests.
//   3. While run #1 is ACTIVE, /raid rebuild 99999 and /raid start 99999 must be
//      rejected without changing runId/seed. Then /bag, /fugubags:bag and
//      /auction sell 100 must all be blocked by the allowlist.
//   4. Loot a raid chest (01-raid-loot), stand on the 2F secondary point for 5s,
//      get auto-extracted, then prove self gear (incl. the cursed helmet) + bag
//      survived, loot stayed with raid_loot/raid_run_id removed, and /bag
//      (GUI open x2) + /auction work again.
//   5. /raid start 12346 -> loot (03-before-death) -> RCON kill.
//      v2 cancels PlayerDeathEvent at LOW: no death screen / no respawn event.
//      Wait for "Raid P4 death", next-tick overworld return, loot gone, no escrow,
//      and the vanishing_curse helmet still present.
//   6. /raid start 12347 -> loot 4..8 units -> 04-primary-extract outside the radius
//      -> OP /raid end -> assert kept units == floor(total * 0.5), no tags, and
//      the vanishing_curse helmet still present.
//   7. Clean the bot inventory and deop.
//
// Screenshots: 01-raid-loot, 02-secondary-extract, 03-before-death, 04-primary-extract.
// Only fugubot1 is used. No bags.yml / player DB / production path is touched.

export const budgetMs = 16 * 60 * 1000;

const BOT = "fugubot1";
const SEED_EXTRACT = 12345;
const SEED_DEATH = 12346;
const SEED_TIMEOUT = 12347;
const EXPECTED_FLOORS = 3;
const EXPECTED_EXTRACTS = 2;
const SELF_GEAR = { diamond_sword: 1, cooked_beef: 8, bundle: 1, iron_helmet: 1 };
const VANISHING_HELMET_SPEC =
  'minecraft:iron_helmet[minecraft:enchantments={"minecraft:vanishing_curse":1}]';
// FuguCore / FuguCommandHub rate-limits player commands at 10s. Keep the
// economy / bag / deathkeep commands 11s apart; raid read commands follow P3.
const COMMAND_GAP_MS = 11_000;
const EXTRACT_SECONDS = 5;
const EXTRACT_RADIUS = 3.0;
const DUNGEON_LOOT = /chests\/simple_dungeon|simple_dungeon\/chests/;
// RaidSessionGuardListener.onCommandPreprocess sends exactly this line.
const GUARD_MESSAGE = "レイド中はそのコマンドを使用できません。";
// Paper stores Bukkit PDC under minecraft:custom_data -> PublicBukkitValues.
// The self-test below verifies this selector shape against the real FuguBag PDC.
const PDC_OPEN = "*[minecraft:custom_data~{PublicBukkitValues:{";
const BAG_SELFTEST_PREDICATE = `${PDC_OPEN}"fugu:bag_rarity":"COMMON"}}]`;
const ABSENT_SELFTEST_PREDICATE = `${PDC_OPEN}"fugu_raid:selftest_absent":1b}}]`;
const RAID_LOOT_PREDICATE = `${PDC_OPEN}"fugu_raid:raid_loot":1b}}]`;

function runIdPredicate(runId) {
  return `${PDC_OPEN}"fugu_raid:raid_run_id":"${runId}"}}]`;
}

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

function requireField(line, key, expected, label) {
  const actual = field(line, key);
  if (actual !== String(expected)) {
    throw new Error(`${label} ${key}=${actual} (want ${expected}): ${line}`);
  }
}

function logFrom(ctx) {
  return typeof ctx.log.length === "function" ? ctx.log.length() : 0;
}

// waitForSince returns only the match, and repeated seeds log an identical line,
// so always search bytes appended after the snapshot.
async function waitForNewLog(ctx, regex, timeoutMs, from = logFrom(ctx)) {
  if (typeof ctx.log.waitForSince === "function" && from > 0) {
    const found = await ctx.log.waitForSince(regex, timeoutMs, from);
    return found.text;
  }
  return String(await ctx.log.waitFor(regex, timeoutMs));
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

function sendCommand(bot, command) {
  bot.chat(command);
  lastPacedCommandAt = Date.now();
}

async function pacedCollect(ctx, bot, command, waitMs = 1_800) {
  await pace(ctx);
  return collect(ctx, bot, command, () => true, waitMs);
}

async function expectGuardBlocked(ctx, bot, command, label) {
  const beforeId = bot.currentWindow ? bot.currentWindow.id : null;
  const lines = await pacedCollect(ctx, bot, command);
  const text = lines.join(" | ");
  if (!text.includes(GUARD_MESSAGE)) {
    throw new Error(`${label}: missing allowlist block message for ${command}: ${text}`);
  }
  await ctx.sleep(400);
  if (bot.currentWindow && bot.currentWindow.id !== beforeId) {
    throw new Error(`${label}: ${command} opened a window despite the guard`);
  }
  return text;
}

async function expectAllowed(ctx, bot, command, normalReply, label) {
  const lines = await pacedCollect(ctx, bot, command);
  const text = lines.join(" | ");
  if (!text.includes(normalReply)) {
    throw new Error(`${label}: ${command} did not reach the command (${normalReply}): ${text}`);
  }
  return text;
}

// /bag opens the real FuguBag GUI. Opening and closing it twice proves the
// raid-denied /bag left no FuguBags Lock.OPEN behind (the second tryLockOpen
// would fail with "今は開けません" or "他の人が使用中です").
async function openBagGui(ctx, bot, label) {
  await pace(ctx);
  const beforeId = bot.currentWindow ? bot.currentWindow.id : null;
  const pending = waitWindow(bot, 12_000);
  sendCommand(bot, "/bag");
  let window = null;
  try {
    window = await pending;
  } catch (err) {
    throw new Error(`${label}: /bag did not open a BagGui: ${err.message}`);
  }
  if (!window || window.id === beforeId) {
    throw new Error(`${label}: /bag returned no new window`);
  }
  await ctx.sleep(600);
  try {
    bot.closeWindow(window);
  } catch (err) {
    ctx.note(`close bag window: ${err.message}`);
  }
  await ctx.sleep(700);
  return window;
}

async function openBagGuiTwice(ctx, bot, label) {
  await openBagGui(ctx, bot, `${label} first`);
  await openBagGui(ctx, bot, `${label} second`);
  return `${label}: /bag GUI opened and closed twice`;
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

async function waitForOverworld(ctx, timeoutMs = 25_000) {
  return waitForDimension(ctx, (text) => /minecraft:overworld|"overworld"/.test(text), timeoutMs, "return to overworld");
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

async function assertNearHome(ctx, bot, home, label, tolerance = 10) {
  const pos = await waitForPosition(
    ctx,
    bot,
    (p) => distance(p, home) <= tolerance,
    10_000,
    `${label} home`
  );
  return `home distance=${distance(pos, home).toFixed(1)}`;
}

async function assertOnRaidFloor(ctx, timeoutMs, label) {
  const deadline = Date.now() + timeoutMs;
  let reply = "";
  while (Date.now() < deadline) {
    reply = await rcon(ctx, `execute as ${BOT} at @s if block ~ ~-1 ~ minecraft:deepslate_tiles`);
    if (/test passed/i.test(reply)) return true;
    await ctx.sleep(300);
  }
  throw new Error(`${label}: bot is not on the raid floor: ${reply}`);
}

// Leaf paths only: data get folds a whole compound to "..." when lore is present.
async function chestLeaf(ctx, chest, path) {
  const [x, y, z] = chest;
  return rcon(ctx, `execute as ${BOT} at @s run data get block ${x} ${y} ${z} ${path}`);
}

async function assertChestHasLoot(ctx, chest, label) {
  const [x, y, z] = chest;
  await tpTo(ctx, x + 0.5, y, z + 2.5, 180, 20);
  await ctx.sleep(900);
  // A loot chest can keep Items empty until the first open; LootTable is the
  // stable pre-open leaf. Items[{Slot:Nb}].id is checked after opening.
  const lootTable = await chestLeaf(ctx, chest, "LootTable");
  if (!DUNGEON_LOOT.test(lootTable)) {
    throw new Error(`${label} chest ${x},${y},${z} has no dungeon loot table: ${lootTable.slice(0, 200)}`);
  }
  return `chest=${x},${y},${z} loot=${lootTable.slice(0, 120)}`;
}

function inventoryCounts(bot) {
  const out = {};
  for (const item of bot.inventory.items()) {
    if (!item) continue;
    out[item.name] = (out[item.name] ?? 0) + item.count;
  }
  return out;
}

function positiveDiff(before, after) {
  let total = 0;
  for (const name of new Set([...Object.keys(before), ...Object.keys(after)])) {
    total += Math.max(0, (after[name] ?? 0) - (before[name] ?? 0));
  }
  return total;
}

function negativeDiff(before, after) {
  let total = 0;
  for (const name of new Set([...Object.keys(before), ...Object.keys(after)])) {
    total += Math.max(0, (before[name] ?? 0) - (after[name] ?? 0));
  }
  return total;
}

async function waitInventory(ctx, bot, predicate, timeoutMs, label) {
  const deadline = Date.now() + timeoutMs;
  let last = {};
  while (Date.now() < deadline) {
    last = inventoryCounts(bot);
    if (predicate(last)) return last;
    await ctx.sleep(200);
  }
  throw new Error(`${label}: inventory did not settle (${JSON.stringify(last)})`);
}

function assertSelfGear(now, label) {
  const missing = [];
  for (const [name, want] of Object.entries(SELF_GEAR)) {
    if ((now[name] ?? 0) < want) missing.push(`${name}=${now[name] ?? 0}/${want}`);
  }
  if (missing.length) throw new Error(`${label}: self gear lost: ${missing.join(", ")}`);
  return `sword=${now.diamond_sword} beef=${now.cooked_beef} bag=${now.bundle} helmet=${now.iron_helmet}`;
}

// Count 1 is asserted by assertSelfGear; this also proves it is still the
// same cursed helmet. Uses the server-side Inventory[{Slot:Nb}] leaf path so
// the test does not depend on the enchantments item-predicate syntax.
async function assertVanishingHelmet(ctx, label) {
  for (let slot = 0; slot < 36; slot += 1) {
    const id = await rcon(ctx, `data get entity ${BOT} Inventory[{Slot:${slot}b}].id`);
    if (!/minecraft:iron_helmet/.test(id)) continue;
    const enchantments = await rcon(
      ctx,
      `data get entity ${BOT} Inventory[{Slot:${slot}b}].components."minecraft:enchantments"`
    );
    if (!/vanishing_curse/.test(enchantments)) {
      throw new Error(
        `${label}: iron_helmet at slot ${slot} lost vanishing_curse: ${enchantments.slice(0, 160)}`
      );
    }
    return `slot ${slot} iron_helmet vanishing_curse=1`;
  }
  throw new Error(`${label}: vanishing_curse iron_helmet not found in slots 0..35`);
}

async function serverSlotEmpty(ctx, slot) {
  const reply = await rcon(ctx, `data get entity ${BOT} Inventory[{Slot:${slot}b}].id`);
  return !/minecraft:/.test(reply);
}

// The empty-slot check trusts a missing item id. Prove the Inventory[{Slot:Nb}]
// path itself works against the known gear/bag before relying on it.
async function verifyInventoryNbtPath(ctx) {
  for (let slot = 0; slot < 36; slot += 1) {
    const reply = await rcon(ctx, `data get entity ${BOT} Inventory[{Slot:${slot}b}].id`);
    if (/minecraft:/.test(reply)) return `Inventory[{Slot:${slot}b}] readable`;
  }
  throw new Error("Inventory NBT path self-check failed: no item id in slots 0..35");
}

async function equipEmptyHand(ctx, bot, label) {
  // Trust the client only after confirming the same hotbar slot is empty
  // server-side; this prevents /auction from ever selling the bag or loot.
  for (let i = 8; i >= 0; i -= 1) {
    if (bot.inventory.slots[36 + i]) continue;
    if (!(await serverSlotEmpty(ctx, i))) continue;
    bot.setQuickBarSlot(i);
    await ctx.sleep(250);
    return i;
  }
  throw new Error(`${label}: no empty hotbar slot for an empty hand`);
}

async function itemPredicate(ctx, predicate) {
  const reply = String(
    await rcon(ctx, `execute if items entity ${BOT} container.* ${predicate}`)
  );
  if (/test passed/i.test(reply)) return true;
  if (/test failed/i.test(reply)) return false;
  throw new Error(`item predicate did not run (${predicate}): ${reply.slice(0, 200)}`);
}

// Runs before the raid and proves the Paper 26.2 PublicBukkitValues selector
// against the real FuguBag: a known string key must match, and an absent key
// must not. If this fails, the later raid_loot checks would be meaningless.
async function pdcSelectorSelfTest(ctx) {
  const bag = await itemPredicate(ctx, BAG_SELFTEST_PREDICATE);
  if (!bag) {
    throw new Error(
      `PDC selector self-test failed: ${BAG_SELFTEST_PREDICATE} did not match the FuguBag`
    );
  }
  const absent = await itemPredicate(ctx, ABSENT_SELFTEST_PREDICATE);
  if (absent) {
    throw new Error(
      `PDC selector self-test failed: absent key matched ${ABSENT_SELFTEST_PREDICATE}`
    );
  }
  return "PDC selector self-test PASS (bag PublicBukkitValues string + absent key)";
}

async function tagState(ctx, runId) {
  const loot = await itemPredicate(ctx, RAID_LOOT_PREDICATE);
  const run = await itemPredicate(ctx, runIdPredicate(runId));
  return { loot, run };
}

async function assertRaidLootTag(ctx, runId, label, timeoutMs = 6_000) {
  const deadline = Date.now() + timeoutMs;
  let last = { loot: false, run: false };
  while (Date.now() < deadline) {
    last = await tagState(ctx, runId);
    if (last.loot && last.run) return last;
    await ctx.sleep(400);
  }
  throw new Error(
    `${label}: expected raid_loot=true raid_run_id=true, got loot=${last.loot} run=${last.run}`
  );
}

async function assertNoRaidLootTag(ctx, runId, label, timeoutMs = 8_000) {
  const deadline = Date.now() + timeoutMs;
  let last = { loot: true, run: true };
  while (Date.now() < deadline) {
    last = await tagState(ctx, runId);
    if (!last.loot && !last.run) return true;
    await ctx.sleep(400);
  }
  throw new Error(
    `${label}: tags remain (raid_loot=${last.loot} raid_run_id=${last.run})`
  );
}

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

function requireRunStatus(line, seed) {
  requireField(line, "state", "READY", "P4 status");
  requireField(line, "run", "ACTIVE", "P4 status");
  requireField(line, "seed", seed, "P4 status");
  requireField(line, "extracts", EXPECTED_EXTRACTS, "P4 status");
  if (!(numeric(line, "participants") >= 1)) throw new Error(`P4 status participants: ${line}`);
  if (!(numeric(line, "remainingSec") > 0)) throw new Error(`P4 status remainingSec: ${line}`);
  const runId = field(line, "runId");
  if (runId === null || runId === "none") throw new Error(`P4 status runId: ${line}`);
}

async function waitForRunActive(ctx, bot, seed, timeoutMs = 30_000) {
  const deadline = Date.now() + timeoutMs;
  let last = "";
  while (Date.now() < deadline) {
    last = await readStatus(ctx, bot);
    if (field(last, "run") === "ACTIVE" && numeric(last, "participants") >= 1) {
      requireRunStatus(last, seed);
      return last;
    }
    await ctx.sleep(1_000);
  }
  throw new Error(`run never became ACTIVE seed=${seed}: ${last}`);
}

async function assertRunIdle(ctx, bot, label, timeoutMs = 25_000) {
  const deadline = Date.now() + timeoutMs;
  let last = "";
  while (Date.now() < deadline) {
    last = await readStatus(ctx, bot);
    if (field(last, "run") === "IDLE") return last;
    await ctx.sleep(1_000);
  }
  throw new Error(`${label}: run not IDLE: ${last}`);
}

async function waitParticipantsZero(ctx, bot, label, timeoutMs = 15_000) {
  const deadline = Date.now() + timeoutMs;
  let last = "";
  while (Date.now() < deadline) {
    last = await readStatus(ctx, bot);
    if (numeric(last, "participants") === 0) return last;
    await ctx.sleep(800);
  }
  throw new Error(`${label}: participants not 0: ${last}`);
}

function parseExtract(line) {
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

function parseChest(line) {
  const coords = /chest=(-?\d+),(-?\d+),(-?\d+)/.exec(line);
  const floor = /floor=(-?\d+)/.exec(line);
  if (!coords || !floor) throw new Error(`bad chest line: ${line}`);
  const chest = [Number(coords[1]), Number(coords[2]), Number(coords[3])];
  if (!chest.every(Number.isFinite)) throw new Error(`bad chest coords: ${line}`);
  return { chest, floor: Number(floor[1]), raw: line };
}

async function readP4Map(ctx, bot, seed) {
  const lines = await collect(
    ctx,
    bot,
    "/raid map",
    (line) =>
      line.includes("seed=") ||
      line.includes("chest=") ||
      line.includes("extract="),
    3_200
  );
  const head = lines.find(
    (line) => line.includes("seed=") && line.includes("floors=") && line.includes("modules=")
  );
  if (!head) throw new Error(`no map header: ${lines.join(" | ").slice(0, 300)}`);
  requireField(head, "seed", seed, "map");
  requireField(head, "floors", EXPECTED_FLOORS, "map");
  if (!(numeric(head, "modules") >= 1)) throw new Error(`map modules: ${head}`);

  const extracts = lines
    .filter((line) => line.includes("extract=") && !line.includes("chest="))
    .map(parseExtract);
  if (extracts.length !== EXPECTED_EXTRACTS) {
    throw new Error(`extracts=${extracts.length} want ${EXPECTED_EXTRACTS}: ${lines.join(" | ").slice(0, 400)}`);
  }
  const primary = extracts.find((point) => point.id === "primary");
  const secondary = extracts.find((point) => point.id === "secondary");
  if (!primary || !secondary) throw new Error(`missing primary/secondary: ${extracts.map((p) => p.raw).join(" | ")}`);
  if (primary.floor !== EXPECTED_FLOORS - 1) {
    throw new Error(`primary floor=${primary.floor} want ${EXPECTED_FLOORS - 1}: ${primary.raw}`);
  }
  if (secondary.floor !== Math.max(0, EXPECTED_FLOORS - 2)) {
    throw new Error(`secondary floor=${secondary.floor} want ${EXPECTED_FLOORS - 2}: ${secondary.raw}`);
  }

  const chests = lines
    .filter((line) => line.includes("chest=") && !line.includes("cell=") && !line.includes("extract="))
    .map(parseChest);
  if (chests.length < 2) throw new Error(`chests=${chests.length}: ${lines.join(" | ").slice(0, 400)}`);
  return { head, extracts, primary, secondary, chests };
}

function pickChest(map) {
  return (map.chests.find((entry) => entry.floor === 0) ?? map.chests[0]).chest;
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
async function openChestWindow(ctx, bot, chest) {
  const [x, y, z] = chest;
  await tpTo(ctx, x + 0.5, y, z + 2.5, 180, 20);
  await ctx.sleep(900);
  const Vec = bot.entity.position.constructor;
  let block = null;
  const deadline = Date.now() + 6_000;
  while (Date.now() < deadline) {
    block = bot.blockAt(new Vec(x, y, z));
    if (block && block.name === "chest") break;
    await ctx.sleep(150);
  }
  if (!block || block.name !== "chest") {
    throw new Error(`chest block is ${block ? block.name : "unloaded"} at ${x},${y},${z}`);
  }
  await bot.lookAt(new Vec(x + 0.5, y + 0.5, z + 0.5), true);
  const beforeId = bot.currentWindow ? bot.currentWindow.id : null;
  const pending = waitWindow(bot, 5_000);
  placeSequence += 1;
  bot._client.write("block_place", {
    hand: "main_hand",
    location: new Vec(x, y, z),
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
    throw new Error(`chest did not open at ${x},${y},${z}`);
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
  await new Promise((resolve) => setTimeout(resolve, 400));
}

async function chestSlotId(ctx, chest, slot) {
  const [x, y, z] = chest;
  const reply = await rcon(
    ctx,
    `execute as ${BOT} at @s run data get block ${x} ${y} ${z} Items[{Slot:${slot}b}].id`
  );
  const match = /"([a-z0-9_]+:[a-z0-9_./]+)"/.exec(reply);
  return match ? match[1] : null;
}

async function chestSlotCountReply(ctx, chest, slot) {
  const [x, y, z] = chest;
  return rcon(
    ctx,
    `execute as ${BOT} at @s run data get block ${x} ${y} ${z} Items[{Slot:${slot}b}].count`
  );
}

function parseChestSlotCount(reply) {
  const match = /(\d+)\s*$/.exec(String(reply ?? ""));
  return match ? Number(match[1]) : 0;
}

async function moveChestSlot(ctx, chest, slot, target) {
  const [x, y, z] = chest;
  const reply = await rcon(
    ctx,
    `execute as ${BOT} at @s run item replace entity ${BOT} ${target} from block ${x} ${y} ${z} container.${slot}`
  );
  if (!/replaced/i.test(reply)) {
    throw new Error(`chest slot ${slot} -> ${target} failed: ${reply.slice(0, 200)}`);
  }
}

// A fixed list of empty slots avoids reusing the same slot while the mineflayer
// window is still catching up. Each candidate is also confirmed server-side so
// item replace can never overwrite self gear or an earlier loot stack.
// Player inventory slots 0..8 are the hotbar and 9..35 the main rows.
async function emptyItemTargets(ctx, bot) {
  const targets = [];
  for (let i = 8; i >= 0; i -= 1) {
    if (bot.inventory.slots[36 + i]) continue;
    if (await serverSlotEmpty(ctx, i)) targets.push(`hotbar.${i}`);
  }
  for (let i = 0; i < 27; i += 1) {
    if (bot.inventory.slots[9 + i]) continue;
    if (await serverSlotEmpty(ctx, 9 + i)) targets.push(`inventory.${i}`);
  }
  return targets;
}

// Withdraw whole chest slots. InventoryOpenEvent tags every chest stack, so
// item replace keeps the raid_loot PDC and also avoids mineflayer's window_items
// parsing. The returned unit count is server-side (slot.count), not guessed.
async function lootChest(ctx, bot, chest, wantMin, wantMax, label) {
  const before = inventoryCounts(bot);
  const targets = await emptyItemTargets(ctx, bot);
  if (!targets.length) throw new Error(`${label}: no empty inventory slots`);
  const window = await openChestWindow(ctx, bot, chest);
  let total = 0;
  let moved = 0;
  try {
    for (let slot = 0; slot < 27 && total < wantMin; slot += 1) {
      const id = await chestSlotId(ctx, chest, slot);
      if (!id) continue;
      const countRaw = await chestSlotCountReply(ctx, chest, slot);
      const count = parseChestSlotCount(countRaw);
      if (!(count > 0)) continue;
      if (count > wantMax - total) continue;
      const target = targets.shift();
      if (!target) throw new Error(`${label}: ran out of empty slots`);
      await moveChestSlot(ctx, chest, slot, target);
      ctx.note(
        `loot move slot=${slot} id=${id} countRaw=${JSON.stringify(countRaw)} count=${count} target=${target}`
      );
      total += count;
      moved += 1;
      await ctx.sleep(350);
    }
    // Fallback: take one full stack even if it overshoots wantMax. The test only
    // needs "at least 4 units" for the 50% branch.
    for (let slot = 0; slot < 27 && total < wantMin; slot += 1) {
      const id = await chestSlotId(ctx, chest, slot);
      if (!id) continue;
      const countRaw = await chestSlotCountReply(ctx, chest, slot);
      const count = parseChestSlotCount(countRaw);
      if (!(count > 0)) continue;
      const target = targets.shift();
      if (!target) throw new Error(`${label}: ran out of empty slots`);
      await moveChestSlot(ctx, chest, slot, target);
      ctx.note(
        `loot fallback slot=${slot} id=${id} countRaw=${JSON.stringify(countRaw)} count=${count} target=${target}`
      );
      total += count;
      moved += 1;
      await ctx.sleep(350);
    }
  } finally {
    await closeChestWindow(bot, window, ctx);
  }
  if (total < wantMin) {
    throw new Error(`${label}: looted ${total} < ${wantMin} units`);
  }
  const after = await waitInventory(
    ctx,
    bot,
    (now) => positiveDiff(before, now) >= total,
    10_000,
    `${label} inventory`
  );
  const gained = positiveDiff(before, after);
  if (gained < total) {
    throw new Error(`${label}: inventory gained ${gained} < server units ${total}`);
  }
  return { total, gained, before, after };
}

async function startRaid(ctx, bot, seed) {
  const from = logFrom(ctx);
  const builtPattern = new RegExp(`Raid P4 built[^\\r\\n]*seed=${seed}[^\\r\\n]*`);
  const startedWait = waitForNewLog(
    ctx,
    new RegExp(`Raid P4 run started[^\\r\\n]*seed=${seed}[^\\r\\n]*`),
    90_000,
    from
  );
  startedWait.catch(() => {});
  await rcon(ctx, `effect give ${BOT} resistance 1200 4 true`);
  sendCommand(bot, `/raid start ${seed}`);
  const started = await startedWait;
  requireField(started, "extracts", EXPECTED_EXTRACTS, "run started");
  if (!(numeric(started, "durationSec") > 0)) throw new Error(`run durationSec: ${started}`);
  const runId = field(started, "runId");
  if (runId === null || runId === "none") throw new Error(`run started runId: ${started}`);
  // A same-seed start may reuse an already built map and skip the "built" line,
  // so treat it as optional evidence instead of a required wait.
  const slice = typeof ctx.log.textSince === "function" ? ctx.log.textSince(from) : "";
  const builtMatch = builtPattern.exec(slice);
  const built = builtMatch ? builtMatch[0] : null;
  if (built) requireField(built, "extracts", EXPECTED_EXTRACTS, "built");
  await waitForDimension(ctx, (text) => /fugu_raid/i.test(text), 45_000, `seed=${seed} teleport`);
  const status = await waitForRunActive(ctx, bot, seed);
  if (field(status, "runId") !== runId) {
    throw new Error(`status runId=${field(status, "runId")} want ${runId}: ${status}`);
  }
  await assertOnRaidFloor(ctx, 10_000, `seed=${seed} entrance`);
  return { built, started, status, runId };
}

async function settleToHome(ctx, bot, home, label) {
  await waitForOverworld(ctx, 25_000);
  await ctx.sleep(1_500);
  const room = await assertNearHome(ctx, bot, home, label);
  return room;
}

async function extractAtSecondary(ctx, bot, map, home) {
  const point = map.secondary;
  // Screenshot outside the extract radius so the 5s channel cannot start during the shot.
  await tpTo(ctx, point.x + EXTRACT_RADIUS + 1.5, point.y + 1, point.z + 0.5, 90, 10);
  await ctx.sleep(700);
  await ctx.shot(bot, "02-secondary-extract");
  const from = logFrom(ctx);
  const extractWait = waitForNewLog(
    ctx,
    new RegExp(
      `Raid P4 extract(?=[^\\r\\n]*player=${BOT})(?=[^\\r\\n]*point=secondary)[^\\r\\n]*`
    ),
    30_000,
    from
  );
  extractWait.catch(() => {});
  await tpTo(ctx, point.x + 0.5, point.y + 1, point.z + 0.5, 0, 0);
  await ctx.sleep((EXTRACT_SECONDS + 6) * 1_000);
  const line = await extractWait;
  const room = await settleToHome(ctx, bot, home, "secondary extract");
  const participants = await waitParticipantsZero(ctx, bot, "secondary extract");
  return { line, room, participants };
}

async function dieInRaid(ctx, bot, home) {
  const from = logFrom(ctx);
  const deathWait = waitForNewLog(
    ctx,
    new RegExp(`Raid P4 death[^\\r\\n]*player=${BOT}[^\\r\\n]*`),
    30_000,
    from
  );
  deathWait.catch(() => {});
  await rcon(ctx, `kill ${BOT}`);
  // v2 cancels PlayerDeathEvent at LOW and restores health, so there is no
  // death screen / respawn event. The only signals are the log and the
  // next-tick return teleport to the saved overworld location.
  const line = await deathWait;
  const room = await settleToHome(ctx, bot, home, "death");
  await ctx.sleep(1_500);
  const status = await waitParticipantsZero(ctx, bot, "death");
  return { line, room, status };
}

async function timeoutFromPrimary(ctx, bot, map, home) {
  const point = map.primary;
  // 04 is taken outside the extract radius; /raid end does the timeout settlement.
  await tpTo(ctx, point.x + EXTRACT_RADIUS + 1.5, point.y + 1, point.z + 0.5, 90, 10);
  await ctx.sleep(700);
  await ctx.shot(bot, "04-primary-extract");
  const from = logFrom(ctx);
  const timeoutWait = waitForNewLog(
    ctx,
    new RegExp(`Raid P4 timeout[^\\r\\n]*player=${BOT}[^\\r\\n]*`),
    30_000,
    from
  );
  timeoutWait.catch(() => {});
  sendCommand(bot, "/raid end");
  const line = await timeoutWait;
  const room = await settleToHome(ctx, bot, home, "timeout");
  await ctx.sleep(1_500);
  const idle = await assertRunIdle(ctx, bot, "timeout");
  return { line, room, idle };
}

export async function run(ctx) {
  let bot = null;
  let opped = false;
  let home = null;
  let baseline = null;
  let map1 = null;
  let loot1 = null;
  let map2 = null;
  let map3 = null;
  let extractRunId = null;
  let deathRunId = null;
  let timeoutRunId = null;
  let extractBefore = null;
  let extractLoot = null;
  let deathLoot = null;
  let timeoutLoot = null;

  try {
    await ctx.step(
      "join bot and prepare self gear + FuguBag",
      async () => {
        bot = await ctx.bots.join(BOT, 90_000);
        opped = true;
        await rcon(ctx, `op ${BOT}`);
        await rcon(ctx, `gamemode survival ${BOT}`);
        await rcon(ctx, `effect clear ${BOT}`);
        await rcon(ctx, `clear ${BOT}`);
        await rcon(ctx, `give ${BOT} minecraft:diamond_sword 1`);
        await rcon(ctx, `give ${BOT} minecraft:cooked_beef 8`);
        const helmet = await rcon(ctx, `give ${BOT} ${VANISHING_HELMET_SPEC} 1`);
        if (!/gave|given/i.test(helmet)) {
          throw new Error(`vanishing_curse helmet give: ${helmet}`);
        }
        const bag = await rcon(ctx, `bag give ${BOT} common`);
        if (!/バッグを渡しました|渡しました/.test(bag)) {
          throw new Error(`bag give: ${bag}`);
        }
        // Keep an empty main hand so the auction probe can never sell gear/loot;
        // /bag falls back to findFirstBag, so it still opens the real FuguBag.
        await equipEmptyHand(ctx, bot, "prepare");
        baseline = await waitInventory(
          ctx,
          bot,
          (now) =>
            (now.diamond_sword ?? 0) >= 1 &&
            (now.cooked_beef ?? 0) >= 8 &&
            (now.bundle ?? 0) >= 1 &&
            (now.iron_helmet ?? 0) >= 1,
          10_000,
          "self gear"
        );
        const gear = assertSelfGear(baseline, "prepare");
        const nbtPath = await verifyInventoryNbtPath(ctx);
        const cursed = await assertVanishingHelmet(ctx, "prepare");
        const selector = await pdcSelectorSelfTest(ctx);
        if (await itemPredicate(ctx, RAID_LOOT_PREDICATE)) {
          throw new Error("raid_loot tag present before the raid");
        }
        home = bot.entity.position.clone();
        await rcon(ctx, `effect give ${BOT} resistance 900 4 true`);
        ctx.note(`baseline ${JSON.stringify(baseline)}`);
        ctx.note(selector);
        ctx.note(`inventory nbt: ${nbtPath}`);
        return `${gear}; ${cursed}; ${selector}; ${nbtPath}; home=${home.x.toFixed(1)},${home.y.toFixed(1)},${home.z.toFixed(1)}; ${bag}`;
      },
      180_000
    );

    await ctx.step(
      "start raid 12345 and verify READY/ACTIVE/2 extracts/remainingSec",
      async () => {
        const first = await startRaid(ctx, bot, SEED_EXTRACT);
        extractRunId = first.runId;
        const firstRemaining = numeric(first.status, "remainingSec");
        await ctx.sleep(4_000);
        const second = await readStatus(ctx, bot);
        requireRunStatus(second, SEED_EXTRACT);
        const secondRemaining = numeric(second, "remainingSec");
        if (!(secondRemaining < firstRemaining)) {
          throw new Error(`remainingSec did not fall: ${firstRemaining} -> ${secondRemaining}`);
        }
        ctx.note(`run1 built: ${first.built ? first.built.slice(0, 320) : "reused/absent"}`);
        ctx.note(`run1 started: ${first.started.slice(0, 240)}`);
        return `${strip(first.status).slice(0, 300)}; remainingSec ${firstRemaining} -> ${secondRemaining}`;
      },
      180_000
    );

    await ctx.step(
      "read /raid map extracts (primary + secondary) and chests",
      async () => {
        map1 = await readP4Map(ctx, bot, SEED_EXTRACT);
        ctx.note(`run1 map: ${map1.head.slice(0, 240)}`);
        ctx.note(`run1 primary: ${map1.primary.raw}`);
        ctx.note(`run1 secondary: ${map1.secondary.raw}`);
        return `primary=${map1.primary.x},${map1.primary.y},${map1.primary.z} floor=${map1.primary.floor}; secondary=${map1.secondary.x},${map1.secondary.y},${map1.secondary.z} floor=${map1.secondary.floor}; chests=${map1.chests.length}`;
      },
      90_000
    );

    await ctx.step(
      "reject /raid rebuild and duplicate /raid start while run #1 is ACTIVE",
      async () => {
        const rebuildLines = await pacedCollect(ctx, bot, "/raid rebuild 99999", 2_500);
        const rebuildText = rebuildLines.join(" | ");
        if (!rebuildText.includes("レイドラン進行中は再生成できません")) {
          throw new Error(`/raid rebuild was not rejected: ${rebuildText}`);
        }
        const startLines = await pacedCollect(ctx, bot, "/raid start 99999", 2_500);
        const startText = startLines.join(" | ");
        if (!startText.includes("既にレイドランが進行中です")) {
          throw new Error(`duplicate /raid start was not rejected: ${startText}`);
        }
        if (!startText.includes(extractRunId)) {
          throw new Error(`duplicate /raid start lost runId=${extractRunId}: ${startText}`);
        }
        await pace(ctx);
        const status = await readStatus(ctx, bot);
        requireRunStatus(status, SEED_EXTRACT);
        if (field(status, "runId") !== extractRunId) {
          throw new Error(`runId changed after rejected starts: ${status}`);
        }
        if (field(status, "seed") !== String(SEED_EXTRACT)) {
          throw new Error(`seed changed after rejected starts: ${status}`);
        }
        ctx.note(`rebuild rejected: ${rebuildText.slice(0, 180)}`);
        ctx.note(`duplicate start rejected: ${startText.slice(0, 220)}`);
        return `rebuild rejected; duplicate start rejected; run=ACTIVE runId=${extractRunId} seed=${SEED_EXTRACT}`;
      },
      120_000
    );

    await ctx.step(
      "block /bag, /fugubags:bag and /auction sell during the raid",
      async () => {
        const bag = await expectGuardBlocked(ctx, bot, "/bag", "raid");
        const namespaced = await expectGuardBlocked(ctx, bot, "/fugubags:bag", "raid");
        const auction = await expectGuardBlocked(ctx, bot, "/auction sell 100", "raid");
        return `bag=${bag.slice(0, 90)}; fugubags:bag=${namespaced.slice(0, 90)}; auction=${auction.slice(0, 90)}`;
      },
      120_000
    );

    await ctx.step(
      "loot the first raid chest and shoot 01-raid-loot",
      async () => {
        const chest = pickChest(map1);
        const check = await assertChestHasLoot(ctx, chest, "run1");
        loot1 = await lootChest(ctx, bot, chest, 2, 3, "run1 loot");
        const serverSlots = [];
        for (let slot = 0; slot < 36; slot += 1) {
          const idReply = await rcon(
            ctx,
            `data get entity ${BOT} Inventory[{Slot:${slot}b}].id`
          );
          const idMatch = /"([^"]+)"/.exec(idReply);
          if (!idMatch) continue;
          const countReply = await rcon(
            ctx,
            `data get entity ${BOT} Inventory[{Slot:${slot}b}].count`
          );
          const count = parseChestSlotCount(countReply);
          const tagReply = await rcon(
            ctx,
            `execute if items entity ${BOT} container.${slot} ${RAID_LOOT_PREDICATE}`
          );
          const tag = /test passed/i.test(tagReply) ? "Y" : "N";
          serverSlots.push(`${slot}:${idMatch[1]}/${count}/tag=${tag}`);
        }
        ctx.note(
          `server inventory after loot chest=${chest.join(",")}: ${serverSlots.join(" ") || "none"}`
        );
        ctx.note(`loot1.after=${JSON.stringify(loot1.after)}`);
        extractBefore = loot1.after;
        const tags = await assertRaidLootTag(ctx, extractRunId, "run1 after chest");
        await ctx.shot(bot, "01-raid-loot");
        ctx.note(`run1 loot total=${loot1.total} gained=${loot1.gained} ${check}`);
        return `total=${loot1.total} gained=${loot1.gained} tags=${JSON.stringify(tags)} ${check}`;
      },
      120_000
    );
    extractLoot = loot1;

    await ctx.step(
      "secondary extract after 5s and verify overworld return",
      async () => {
        const result = await extractAtSecondary(ctx, bot, map1, home);
        const now = await waitInventory(
          ctx,
          bot,
          (counts) => positiveDiff(baseline, counts) >= extractLoot.total,
          10_000,
          "after extract"
        );
        const gear = assertSelfGear(now, "after extract");
        const kept = positiveDiff(baseline, now);
        if (kept < extractLoot.total) {
          throw new Error(`extract kept ${kept} < looted ${extractLoot.total}`);
        }
        const changed = positiveDiff(extractBefore, now);
        const lostInExtract = negativeDiff(extractBefore, now);
        if (changed !== 0 || lostInExtract !== 0) {
          throw new Error(
            `extract changed inventory: gained=${changed} lost=${lostInExtract}`
          );
        }
        const logLoot = numeric(result.line, "lootItems");
        if (logLoot !== extractLoot.total) {
          throw new Error(`extract log lootItems=${logLoot} want ${extractLoot.total}: ${result.line}`);
        }
        await assertNoRaidLootTag(ctx, extractRunId, "after extract");
        const cursed = await assertVanishingHelmet(ctx, "after extract");
        if (numeric(result.participants, "participants") !== 0) {
          throw new Error(`extract participants: ${result.participants}`);
        }
        ctx.note(`extract log: ${result.line.slice(0, 240)}`);
        return `${result.room}; ${gear}; ${cursed}; kept=${kept}; ${result.participants.slice(0, 200)}`;
      },
      120_000
    );

    await ctx.step(
      "bag GUI opens twice and auction is usable in the overworld",
      async () => {
        const bag = await openBagGuiTwice(ctx, bot, "post-extract");
        await equipEmptyHand(ctx, bot, "post-extract");
        const auction = await expectAllowed(
          ctx,
          bot,
          "/auction sell 100",
          "手に出すアイテムがありません",
          "overworld"
        );
        return `${bag}; auction=${auction.slice(0, 90)}`;
      },
      120_000
    );

    await ctx.step(
      "assert the extracted run auto-returned to IDLE",
      async () => {
        const idle = await assertRunIdle(ctx, bot, "after extract");
        return `run=${field(idle, "run")} runId=${field(idle, "runId")} participants=${field(idle, "participants")}`;
      },
      60_000
    );

    await ctx.step(
      "start raid 12346, read map and loot before death",
      async () => {
        await tpTo(ctx, home.x, home.y, home.z, 0, 0);
        await ctx.sleep(700);
        const first = await startRaid(ctx, bot, SEED_DEATH);
        deathRunId = first.runId;
        map2 = await readP4Map(ctx, bot, SEED_DEATH);
        const chest = pickChest(map2);
        const check = await assertChestHasLoot(ctx, chest, "run2");
        deathLoot = await lootChest(ctx, bot, chest, 2, 3, "run2 loot");
        const tags = await assertRaidLootTag(ctx, deathRunId, "run2 before death");
        await ctx.shot(bot, "03-before-death");
        ctx.note(`run2 built: ${first.built ? first.built.slice(0, 320) : "reused/absent"}`);
        ctx.note(`run2 loot total=${deathLoot.total} gained=${deathLoot.gained} ${check}`);
        return `total=${deathLoot.total} gained=${deathLoot.gained} tags=${JSON.stringify(tags)} ${check}`;
      },
      210_000
    );

    await ctx.step(
      "die in the raid: loot lost, self gear and bag 100%, DeathKeep skipped",
      async () => {
        const before = inventoryCounts(bot);
        const result = await dieInRaid(ctx, bot, home);
        await assertNoRaidLootTag(ctx, deathRunId, "after death");
        const cursed = await assertVanishingHelmet(ctx, "after death");
        const after = await waitInventory(
          ctx,
          bot,
          (now) =>
            negativeDiff(before, now) === deathLoot.total && positiveDiff(before, now) === 0,
          10_000,
          "after death"
        );
        const gear = assertSelfGear(after, "after death");
        const lost = negativeDiff(before, after);
        if (lost !== deathLoot.total) {
          throw new Error(`death lost ${lost} units, expected ${deathLoot.total}`);
        }
        const logLost = numeric(result.line, "lostItems");
        if (logLost !== deathLoot.total) {
          throw new Error(`death log lostItems=${logLost} want ${deathLoot.total}: ${result.line}`);
        }
        const gained = positiveDiff(before, after);
        if (gained !== 0) throw new Error(`death gained ${gained} units`);
        if (numeric(result.status, "participants") !== 0) {
          throw new Error(`death participants: ${result.status}`);
        }
        await equipEmptyHand(ctx, bot, "post-death");
        const deathkeep = await expectAllowed(
          ctx,
          bot,
          "/deathkeep",
          "未処理の死亡 escrow がありません",
          "after death"
        );
        ctx.note(`death log: ${result.line.slice(0, 240)}`);
        return `${result.room}; ${gear}; ${cursed}; lost=${lost}; ${deathkeep.slice(0, 110)}`;
      },
      150_000
    );

    await ctx.step(
      "assert the death run auto-returned to IDLE",
      async () => {
        const idle = await assertRunIdle(ctx, bot, "after death");
        return `run=${field(idle, "run")} runId=${field(idle, "runId")} participants=${field(idle, "participants")}`;
      },
      60_000
    );

    await ctx.step(
      "start raid 12347 and loot 4..8 units",
      async () => {
        await tpTo(ctx, home.x, home.y, home.z, 0, 0);
        await ctx.sleep(700);
        const first = await startRaid(ctx, bot, SEED_TIMEOUT);
        timeoutRunId = first.runId;
        map3 = await readP4Map(ctx, bot, SEED_TIMEOUT);
        const chest = pickChest(map3);
        const check = await assertChestHasLoot(ctx, chest, "run3");
        timeoutLoot = await lootChest(ctx, bot, chest, 4, 8, "run3 loot");
        if (timeoutLoot.total < 4) throw new Error(`run3 loot ${timeoutLoot.total} < 4 units`);
        const tags = await assertRaidLootTag(ctx, timeoutRunId, "run3 before timeout");
        ctx.note(`run3 built: ${first.built ? first.built.slice(0, 320) : "reused/absent"}`);
        ctx.note(`run3 loot total=${timeoutLoot.total} gained=${timeoutLoot.gained} ${check}`);
        return `total=${timeoutLoot.total} gained=${timeoutLoot.gained} tags=${JSON.stringify(tags)} ${check}`;
      },
      210_000
    );

    await ctx.step(
      "timeout keeps floor(total*0.5), self gear survives, tags removed",
      async () => {
        // beforeSettle includes the tagged run3 loot; timeoutLoot.before is the
        // pre-loot baseline (self gear + earlier untagged loot).
        const beforeSettle = inventoryCounts(bot);
        const expected = Math.floor(timeoutLoot.total * 0.5);
        const expectedLost = timeoutLoot.total - expected;
        const result = await timeoutFromPrimary(ctx, bot, map3, home);
        await assertNoRaidLootTag(ctx, timeoutRunId, "after timeout");
        const cursed = await assertVanishingHelmet(ctx, "after timeout");
        const after = await waitInventory(
          ctx,
          bot,
          (now) => positiveDiff(timeoutLoot.before, now) === expected,
          10_000,
          "after timeout"
        );
        const gear = assertSelfGear(after, "after timeout");
        const kept = positiveDiff(timeoutLoot.before, after);
        const lost = negativeDiff(beforeSettle, after);
        if (kept !== expected) {
          throw new Error(`timeout kept ${kept} units, expected floor(${timeoutLoot.total}*0.5)=${expected}`);
        }
        if (lost !== expectedLost) {
          throw new Error(`timeout lost ${lost} units, expected ${expectedLost}`);
        }
        const logKept = numeric(result.line, "keptItems");
        const logLost = numeric(result.line, "lostItems");
        if (logKept !== expected) {
          throw new Error(`timeout log keptItems=${logKept} want ${expected}: ${result.line}`);
        }
        if (logLost !== expectedLost) {
          throw new Error(`timeout log lostItems=${logLost} want ${expectedLost}: ${result.line}`);
        }
        ctx.note(`timeout log: ${result.line.slice(0, 240)}`);
        return `${result.room}; ${gear}; ${cursed}; loot=${timeoutLoot.total} kept=${kept} lost=${lost}; run=${field(result.idle, "run")}`;
      },
      150_000
    );

    await ctx.step(
      "clean fugubot1 inventory and deop",
      async () => {
        await rcon(ctx, `effect clear ${BOT}`);
        await rcon(ctx, `clear ${BOT}`);
        await rcon(ctx, `gamemode survival ${BOT}`);
        await rcon(ctx, `tp ${BOT} ${home.x} ${home.y} ${home.z} 0 0`);
        await ctx.sleep(500);
        const left = await dimension(ctx);
        await rcon(ctx, `deop ${BOT}`);
        opped = false;
        return `cleared; dimension=${left}`;
      },
      60_000
    );
  } finally {
    if (bot) {
      try {
        if (!/minecraft:overworld/.test(await dimension(ctx))) {
          sendCommand(bot, "/raid leave");
          await ctx.sleep(1_500);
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
  }
}
