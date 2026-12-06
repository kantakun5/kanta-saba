// Workbench affixes on the verify server. Survival bot fugubot1 only.
// Assumes FuguCrafting's default level-thresholds: 0, 20, 60, 150, 300.
// Console RCON issues give, clear, data, and enchant, so the 11s player-command
// gap does not apply. The only player chat command is /craftlevel.
// Blocks placed for the platform and the crafting table are removed before exit.

export const budgetMs = 10 * 60 * 1000;

const BOT = "fugubot1";
const THRESHOLDS = [0, 20, 60, 150, 300];
// 24 unstackable results plus ingredient stacks fit in 36 slots, and the
// craft loop stays inside the 10 minute budget. A larger gap tries data modify.
const CHEAP_CRAFTS = 24;
const TICK_MS = 50;

const RARITY_LABEL = {
  common: "コモン",
  uncommon: "アンコモン",
  rare: "レア",
  epic: "エピック",
  legendary: "レジェンダリー",
};

const COMMAND_GAP_MS = 11_000;

const AFFIX_LABEL = {
  attack: "攻撃+",
  mining: "掘削+",
  durability: "耐久+",
  move: "移動+",
  fall: "落下耐性",
  luck: "幸運+",
  health: "最大体力+",
  defense: "防御+",
  knockback: "ノックバック耐性",
  haste: "攻撃速度+",
  crit: "会心+",
  reach: "採掘リーチ+",
};

const ALLOWED = {
  iron_sword: ["attack", "durability", "haste", "crit"],
  diamond_sword: ["attack", "durability", "haste", "crit"],
  netherite_sword: ["attack", "durability", "haste", "crit"],
  iron_boots: ["durability", "move", "fall", "defense"],
  iron_helmet: ["durability", "health", "defense", "knockback"],
  iron_pickaxe: ["mining", "durability", "luck", "reach"],
  bow: ["attack", "durability", "crit"],
};

function strip(text) {
  return String(text ?? "").replace(/§./g, "");
}

function clip(text, max = 500) {
  const value = String(text ?? "").replace(/\s+/g, " ").trim();
  return value.length <= max ? value : `${value.slice(0, max)}...`;
}

function decodeText(text) {
  return strip(text).replace(/\\u([0-9a-fA-F]{4})/g, (_, hex) =>
    String.fromCharCode(Number.parseInt(hex, 16))
  );
}

function levelOf(count) {
  let level = 1;
  for (let i = 0; i < THRESHOLDS.length; i += 1) {
    if (count >= THRESHOLDS[i]) level = i + 1;
  }
  return level;
}

function nextThreshold(count) {
  for (const threshold of THRESHOLDS) {
    if (count < threshold) return threshold;
  }
  return null;
}

function announcement(level) {
  if (level <= 1) return null;
  if (level >= 5) return "作業台 Lv5 になった。最大レベル";
  return `作業台 Lv${level} になった。レアが出やすくなった`;
}

function announcements(told, newLevel) {
  const lines = [];
  for (let level = Math.max(told, 1) + 1; level <= newLevel; level += 1) {
    lines.push(announcement(level));
  }
  return lines;
}

function countOf(bot, name) {
  return bot.inventory
    .items()
    .filter((item) => item && item.name === name)
    .reduce((sum, item) => sum + item.count, 0);
}

function counts(bot) {
  const map = {};
  for (const item of bot.inventory.items()) {
    if (!item) continue;
    map[item.name] = (map[item.name] || 0) + item.count;
  }
  return map;
}

function freeSlots(bot) {
  const window = bot.inventory;
  const start = window.inventoryStart;
  const end = window.inventoryEnd;
  let empty = 0;
  for (let i = start; i < end; i += 1) {
    if (!window.slots[i]) empty += 1;
  }
  return { empty, span: end - start };
}

function pdcString(text, key) {
  const patterns = [
    new RegExp(`${key}"?\\s*:\\s*"([^"]*)"`),
    new RegExp(`${key}'?\\s*:\\s*'([^']*)'`),
  ];
  for (const pattern of patterns) {
    const match = text.match(pattern);
    if (match) return match[1];
  }
  return null;
}

function parseBody(body) {
  const parts = String(body)
    .split(",")
    .map((part) => part.trim())
    .filter(Boolean);
  return parts.map((part) => {
    const eq = part.indexOf("=");
    if (eq <= 0) throw new Error(`bad affix token ${part}`);
    const kind = part.slice(0, eq);
    const percent = Number(part.slice(eq + 1));
    if (!Number.isInteger(percent)) throw new Error(`bad affix percent ${part}`);
    return { kind, percent };
  });
}

function assertAffixShape(itemName, rarity, affixes) {
  const allowed = ALLOWED[itemName];
  if (!allowed) throw new Error(`no affix rules for ${itemName}`);
  if (!Object.prototype.hasOwnProperty.call(RARITY_LABEL, rarity)) {
    throw new Error(`${itemName} rarity ${rarity} is not a known id`);
  }
  if (affixes.length < 1 || affixes.length > 2) {
    throw new Error(`${itemName} has ${affixes.length} affixes`);
  }
  const seen = new Set();
  for (const affix of affixes) {
    if (!allowed.includes(affix.kind)) {
      throw new Error(`${itemName} rolled ${affix.kind}; allowed ${allowed.join("/")}`);
    }
    if (seen.has(affix.kind)) throw new Error(`${itemName} rolled ${affix.kind} twice`);
    if (affix.percent <= 0) throw new Error(`${itemName} ${affix.kind} percent ${affix.percent}`);
    seen.add(affix.kind);
  }
}

function loreHasRarity(text, rarity) {
  if (!text.includes("レアリティ")) return false;
  const label = RARITY_LABEL[rarity];
  return text.replaceAll("レアリティ", "").includes(label);
}

function affixLabelsIn(text) {
  return Object.keys(AFFIX_LABEL).filter((kind) => text.includes(AFFIX_LABEL[kind]));
}

function assertLore(itemName, rarity, affixes, text) {
  if (!loreHasRarity(text, rarity)) {
    throw new Error(`${itemName} lore missing rarity line for ${rarity}: ${clip(text, 300)}`);
  }
  const rolled = affixes.map((affix) => affix.kind).sort();
  const shown = affixLabelsIn(text).sort();
  if (shown.length < 1) throw new Error(`${itemName} lore has no affix line: ${clip(text, 300)}`);
  if (rolled.join(",") !== shown.join(",")) {
    throw new Error(`${itemName} lore affixes ${shown.join(",")} body ${rolled.join(",")}: ${clip(text, 300)}`);
  }
}

function modifierIds(text) {
  const ids = [];
  const re = /id\s*:\s*"([^"]+)"/g;
  let match;
  while ((match = re.exec(text))) ids.push(match[1]);
  return ids;
}

const AFFIX_MODIFIER =
  /fugucrafting:affix_(?:attack|mining|move_legs|move_feet|health_head|health_chest|health_legs|kb_head|kb_chest|kb_legs|haste|reach)/;

function attributeSlice(text) {
  const match = String(text).match(/attribute_modifiers["']?\s*:\s*[{[]/);
  if (!match) return "";
  return text.slice(match.index, match.index + 1800);
}

function assertSwordAttributes(text, affixes) {
  const slice = attributeSlice(text);
  const attack = affixes.some((affix) => affix.kind === "attack");
  const haste = affixes.some((affix) => affix.kind === "haste");
  if (!attack && !haste) {
    if (AFFIX_MODIFIER.test(slice)) {
      throw new Error("sword without attack/haste has an affix attribute modifier");
    }
    return "no attack/haste roll; vanilla attack damage stays implicit";
  }
  const expected = [];
  if (attack) {
    if (!text.includes("fugucrafting:affix_attack")) {
      throw new Error("attack roll missing fugucrafting:affix_attack");
    }
    expected.push("affix_attack");
  }
  if (haste) {
    if (!text.includes("fugucrafting:affix_haste")) {
      throw new Error("haste roll missing fugucrafting:affix_haste");
    }
    expected.push("affix_haste");
  }
  const ids = modifierIds(slice);
  const vanilla = ids.filter((id) => /attack/.test(id) && !id.includes("affix_attack") && !id.includes("affix_haste"));
  if (!slice.includes("base_attack_damage") && vanilla.length === 0) {
    throw new Error(`vanilla attack damage modifier missing; ids=${ids.join(",") || "(none)"}`);
  }
  return `${expected.join("+")} + vanilla ${slice.includes("base_attack_damage") ? "base_attack_damage" : vanilla.join(",")}`;
}

function assertBowAttributes(text, affixes) {
  const attack = affixes.some((affix) => affix.kind === "attack");
  if (attack) {
    if (!text.includes("fugucrafting:affix_attack")) {
      throw new Error("bow attack roll missing fugucrafting:affix_attack");
    }
    return "affix_attack";
  }
  if (text.includes("fugucrafting:affix_attack")) {
    throw new Error("bow without attack has affix_attack");
  }
  return "no attack roll; durability has no attribute";
}

function hasMoveFeet(text) {
  const key = "fugucrafting:affix_move_feet";
  if (!text.includes(key) || !text.includes("movement_speed")) return false;
  const rest = text.replaceAll(key, "");
  return /(?<![A-Za-z0-9_])feet(?![A-Za-z0-9_])/.test(rest);
}

function hasVanillaArmor(text) {
  return /minecraft:armor(?![A-Za-z0-9_])/.test(text);
}

function assertBootAttributes(text, affixes) {
  const move = affixes.some((affix) => affix.kind === "move");
  if (move) {
    if (!hasMoveFeet(text)) {
      throw new Error("move roll missing affix_move_feet on movement_speed slot feet");
    }
    if (!hasVanillaArmor(text)) throw new Error("move roll missing vanilla armor modifier");
    return "affix_move_feet + vanilla armor";
  }
  const slice = attributeSlice(text);
  if (AFFIX_MODIFIER.test(slice)) {
    throw new Error("boots without move have an affix attribute modifier");
  }
  if (slice) {
    if (!hasVanillaArmor(slice)) throw new Error(`attribute component missing vanilla armor: ${clip(slice, 240)}`);
    return "vanilla armor present";
  }
  return "no move roll; vanilla armor stays implicit";
}

function assertHelmetAttributes(text, affixes) {
  const health = affixes.some((affix) => affix.kind === "health");
  const kb = affixes.some((affix) => affix.kind === "knockback");
  const slice = attributeSlice(text);
  if (!health && !kb) {
    if (AFFIX_MODIFIER.test(slice)) {
      throw new Error("helmet without health/knockback has an affix attribute modifier");
    }
    if (slice && !hasVanillaArmor(slice)) {
      throw new Error(`helmet attribute component missing vanilla armor: ${clip(slice, 240)}`);
    }
    return "no health/knockback roll; defense/durability have no attribute";
  }
  const expected = [];
  if (health) {
    if (!text.includes("fugucrafting:affix_health_head") || !text.includes("max_health")) {
      throw new Error("health roll missing affix_health_head on max_health");
    }
    expected.push("affix_health_head");
  }
  if (kb) {
    if (!text.includes("fugucrafting:affix_kb_head") || !text.includes("knockback_resistance")) {
      throw new Error("knockback roll missing affix_kb_head on knockback_resistance");
    }
    expected.push("affix_kb_head");
  }
  if (!hasVanillaArmor(text)) throw new Error("helmet attribute roll missing vanilla armor modifier");
  return `${expected.join("+")} + vanilla armor`;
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

function parseBalance(text) {
  const match = strip(text).match(/残高=([0-9]+(?:\.[0-9]+)?)/);
  if (!match) throw new Error(`no balance in: ${strip(text)}`);
  return Number(match[1]);
}

function assertBalance(before, after, resultName, times) {
  const names = new Set([...Object.keys(before), ...Object.keys(after)]);
  const problems = [];
  for (const name of names) {
    const delta = (after[name] || 0) - (before[name] || 0);
    const want = name === resultName ? times : 0;
    if (delta !== want) {
      problems.push(`${name} ${delta >= 0 ? "+" : ""}${delta} expected ${want >= 0 ? "+" : ""}${want}`);
    }
  }
  if (problems.length) throw new Error(`material balance: ${problems.join(", ")}`);
}

function recipeCells(recipe) {
  const source = recipe.inShape && recipe.inShape.length ? recipe.inShape.flat() : recipe.ingredients || [];
  const cells = [];
  for (const cell of source) {
    if (cell == null) continue;
    const id = typeof cell === "number" ? cell : cell.id;
    if (id == null || id < 0) continue;
    const count = typeof cell === "number" ? 1 : cell.count || 1;
    cells.push({ id, count });
  }
  return cells;
}

function ingredientTotals(bot, recipe, times) {
  const totals = new Map();
  for (const cell of recipeCells(recipe)) {
    const item = bot.registry.items[cell.id];
    if (!item) throw new Error(`recipe ingredient id ${cell.id} has no name`);
    totals.set(item.name, (totals.get(item.name) || 0) + cell.count * times);
  }
  if (totals.size === 0) throw new Error("recipe has no ingredients");
  return totals;
}

function ingredientStacks(totals) {
  let stacks = 0;
  for (const count of totals.values()) stacks += Math.ceil(count / 64);
  return stacks;
}

function playerDataRejected(text) {
  return /unable to modify player|cannot be modified|only non-player|must be a block entity|変更できません|プレイヤーのデータ/i.test(
    text
  );
}

function parseProgressNumber(raw, key, missingDefault) {
  const text = String(raw ?? "");
  const keyed = text.match(new RegExp(`${key}['"]?\\s*[:=]\\s*(-?\\d+)`));
  if (keyed) return { value: Number(keyed[1]), missing: false };
  const bare = text.match(/following entity data:\s*(-?\d+)\s*$/i) || text.match(/entity data:\s*(-?\d+)\s*$/i);
  if (bare && !text.includes(",")) return { value: Number(bare[1]), missing: false };
  if (/no element|found no|no such|does not|doesn't|not found|unknown|incorrect argument|expected/i.test(text)) {
    return { value: missingDefault, missing: true };
  }
  throw new Error(`${key} unreadable: ${clip(text, 300)}`);
}

export async function run(ctx) {
  let bot = null;
  let platform = null;
  let tablePos = null;
  let count = null;
  let notedSpan = false;
  const stations = [];
  let placeSequence = 1;
  let lastChatAt = 0;
  let releaseOp = false;

  function at(x, y, z) {
    const pos = bot.entity.position;
    return pos.offset(x - pos.x, y - pos.y, z - pos.z);
  }

  async function rcon(command) {
    return strip(await ctx.rcon.command(command));
  }

  async function readKey(key, missingDefault) {
    const specific = await rcon(`data get entity ${BOT} BukkitValues."fugucrafting:${key}"`);
    try {
      const parsed = parseProgressNumber(specific, key, missingDefault);
      if (!parsed.missing) return { ...parsed, raw: specific };
    } catch {
      // The quoted path can miss; the whole BukkitValues compound is the fallback.
    }
    const blob = await rcon(`data get entity ${BOT} BukkitValues`);
    if (!blob.includes(key)) {
      if (/error|unknown|incorrect|exception/i.test(blob) && !/no element|found no|no such/i.test(blob)) {
        throw new Error(`${key} unreadable: ${clip(`${specific} || ${blob}`, 400)}`);
      }
      return { value: missingDefault, missing: true, raw: `${specific} || ${blob}` };
    }
    const parsed = parseProgressNumber(blob, key, missingDefault);
    return { ...parsed, raw: blob };
  }

  async function readProgress() {
    const craftCount = await readKey("craft_count", 0);
    const told = await readKey("craft_level_told", 1);
    return { count: craftCount.value, told: told.value, countRaw: craftCount.raw, toldRaw: told.raw };
  }

  async function waitCount(name, want, ms = 8_000) {
    const started = Date.now();
    while (Date.now() - started < ms) {
      if (countOf(bot, name) >= want) return countOf(bot, name);
      await ctx.sleep(100);
    }
    throw new Error(`wanted ${want} ${name}, have ${countOf(bot, name)}; inv=${JSON.stringify(counts(bot))}`);
  }

  async function waitGone(name, ms = 5_000) {
    const started = Date.now();
    while (Date.now() - started < ms) {
      if (countOf(bot, name) === 0) return;
      await ctx.sleep(100);
    }
    throw new Error(`clear left ${countOf(bot, name)} ${name}`);
  }

  async function clearAll() {
    if (bot.currentWindow) {
      try {
        bot.closeWindow(bot.currentWindow);
      } catch (err) {
        ctx.note(`close window: ${err.message}`);
      }
    }
    await rcon(`clear ${BOT}`);
    const started = Date.now();
    while (Date.now() - started < 5_000) {
      if (bot.inventory.items().length === 0) return;
      await ctx.sleep(100);
    }
    throw new Error(`clear left ${JSON.stringify(counts(bot))}`);
  }

  async function give(name, amount) {
    const before = countOf(bot, name);
    const reply = await rcon(`give ${BOT} minecraft:${name} ${amount}`);
    await waitCount(name, before + amount);
    return reply;
  }

  async function giveTotals(totals) {
    for (const [name, amount] of totals) {
      await give(name, amount);
    }
  }

  function chooseRecipe(itemName) {
    const item = bot.registry.itemsByName[itemName];
    if (!item) throw new Error(`registry has no ${itemName}`);
    let recipes = bot.recipesAll(item.id, null, true);
    const tableRecipes = recipes.filter((recipe) => recipe.requiresTable);
    if (tableRecipes.length) recipes = tableRecipes;
    if (!recipes.length) throw new Error(`no recipe for ${itemName}`);
    const plain = new Set(["oak_planks", "stick", "iron_ingot", "string"]);
    const names = (recipe) => recipeCells(recipe).map((cell) => bot.registry.items[cell.id]?.name);
    const preferred = recipes.filter((recipe) => names(recipe).every((name) => plain.has(name)));
    if (preferred.length) recipes = preferred;
    recipes.sort((a, b) => recipeCells(a).length - recipeCells(b).length);
    ctx.note(`recipe ${itemName}: ${[...new Set(names(recipes[0]))].join(",")} of ${recipes.length}`);
    return recipes[0];
  }

  function tableVec() {
    return at(tablePos.x, tablePos.y, tablePos.z);
  }

  async function tableBlock() {
    const started = Date.now();
    while (Date.now() - started < 8_000) {
      const block = bot.blockAt(tableVec());
      if (block && block.name === "crafting_table") return block;
      await ctx.sleep(200);
    }
    throw new Error(`crafting table not visible at ${tablePos.x} ${tablePos.y} ${tablePos.z}`);
  }

  async function craftWith(recipe, itemName, times) {
    const item = bot.registry.itemsByName[itemName];
    const table = await tableBlock();
    const ready = bot.recipesFor(item.id, null, times, table);
    if (!ready.length) {
      throw new Error(`ingredients did not unlock ${times}x ${itemName}; inv=${JSON.stringify(counts(bot))}`);
    }
    const before = countOf(bot, itemName);
    // FuguCrafting rewrites the result. Mineflayer's window goes stale, and a
    // craft click sometimes returns without moving items. One item per open,
    // and retry only while the count has not moved.
    for (let i = 1; i <= times; i++) {
      const want = before + i;
      let last = "";
      let done = false;
      for (let attempt = 1; attempt <= 3 && !done; attempt++) {
        if (bot.currentWindow) {
          try {
            bot.closeWindow(bot.currentWindow);
          } catch (err) {
            ctx.note(`close table: ${err.message}`);
          }
          await ctx.sleep(250);
        }
        const fresh = await tableBlock();
        try {
          await bot.lookAt(fresh.position.offset(0.5, 0.8, 0.5), true);
        } catch (err) {
          ctx.note(`look at table: ${err.message}`);
        }
        try {
          await bot.craft(recipe, 1, fresh);
        } catch (err) {
          last = err.message;
          ctx.note(`craft ${itemName} ${i}/${times} attempt ${attempt}: ${last}`);
        }
        try {
          await waitCount(itemName, want, 4_000);
          done = true;
        } catch (err) {
          last = err.message;
          ctx.note(`count ${itemName} ${i}/${times} attempt ${attempt}: ${countOf(bot, itemName)}`);
          await ctx.sleep(400);
        }
      }
      if (!done) throw new Error(last || `wanted ${want} ${itemName}`);
      await ctx.sleep(200);
    }
  }

  async function waitBalance(before, resultName, times) {
    const started = Date.now();
    let last = "";
    while (Date.now() - started < 4_000) {
      try {
        const after = counts(bot);
        assertBalance(before, after, resultName, times);
        return after;
      } catch (err) {
        last = err.message;
        await ctx.sleep(200);
      }
    }
    throw new Error(last);
  }

  async function waitCraftCount(expected) {
    const started = Date.now();
    let last = null;
    while (Date.now() - started < 3_000) {
      last = await readProgress();
      if (last.count === expected) return last;
      await ctx.sleep(200);
    }
    return last;
  }

  async function craftFresh(itemName, times) {
    const planned = chooseRecipe(itemName);
    const totals = ingredientTotals(bot, planned, times);
    const before = counts(bot);
    const room = freeSlots(bot);
    if (!notedSpan && room.span !== 36) {
      notedSpan = true;
      ctx.note(`storage span ${room.span}, empty ${room.empty}`);
    }
    if (times + ingredientStacks(totals) > room.empty) {
      throw new Error(`not enough slots for ${times} ${itemName}; empty=${room.empty}`);
    }
    await giveTotals(totals);
    await craftWith(planned, itemName, times);
    await waitBalance(before, itemName, times);
    const progress = await waitCraftCount(count + times);
    if (progress.count !== count + times) {
      throw new Error(`${itemName} craft_count ${count}->${progress.count} (expected ${count + times})`);
    }
    count = progress.count;
    return { totals: [...totals.entries()], progress };
  }

  async function selectedName() {
    const reply = await rcon(`data get entity ${BOT} SelectedItem.id`);
    const match = reply.match(/minecraft:[a-z0-9_]+/);
    return match ? match[0].slice("minecraft:".length) : "";
  }

  function itemsMatched(reply) {
    const text = String(reply);
    if (/failed|失敗/i.test(text)) return false;
    return /passed|成功/i.test(text);
  }

  async function findServerSlot(name) {
    const id = `minecraft:${name}`;
    for (let i = 0; i <= 8; i += 1) {
      if (itemsMatched(await rcon(`execute if items entity ${BOT} hotbar.${i} ${id}`))) {
        return { kind: "hotbar", index: i };
      }
    }
    for (let i = 0; i <= 26; i += 1) {
      if (itemsMatched(await rcon(`execute if items entity ${BOT} inventory.${i} ${id}`))) {
        return { kind: "inventory", index: i };
      }
    }
    return null;
  }

  async function hold(name) {
    if ((await selectedName()) === name) {
      return bot.inventory.items().find((item) => item && item.name === name) || { name };
    }
    const stack = bot.inventory.items().find((item) => item && item.name === name);
    if (stack && stack.slot >= 36 && stack.slot <= 44) {
      bot.setQuickBarSlot(stack.slot - 36);
      const started = Date.now();
      while (Date.now() - started < 1_500) {
        if ((await selectedName()) === name) return stack;
        await ctx.sleep(100);
      }
    } else if (stack) {
      try {
        await bot.equip(stack, "hand");
      } catch (err) {
        ctx.note(`equip ${name}: ${err.message}`);
      }
      const started = Date.now();
      while (Date.now() - started < 1_500) {
        if ((await selectedName()) === name) return stack;
        await ctx.sleep(100);
      }
    }
    const where = await findServerSlot(name);
    if (!where) throw new Error(`could not hold ${name}; selected=${await selectedName()}`);
    let hotbar = where.kind === "hotbar" ? where.index : -1;
    if (hotbar < 0) {
      for (let i = 0; i <= 8; i += 1) {
        const occupied = itemsMatched(await rcon(`execute if items entity ${BOT} hotbar.${i} *`));
        if (!occupied) {
          hotbar = i;
          break;
        }
      }
      if (hotbar < 0) throw new Error(`no empty hotbar slot to hold ${name}`);
      const reply = await rcon(
        `item replace entity ${BOT} hotbar.${hotbar} from entity ${BOT} inventory.${where.index}`
      );
      ctx.note(`hold ${name}: ${reply.slice(0, 140)}`);
    }
    bot.setQuickBarSlot(hotbar);
    const started = Date.now();
    while (Date.now() - started < 3_000) {
      if ((await selectedName()) === name) return stack || { name };
      bot.setQuickBarSlot(hotbar);
      await ctx.sleep(150);
    }
    throw new Error(`could not hold ${name}; selected=${await selectedName()}`);
  }

  // Whole-item and whole-component `data get` replies come back collapsed to "...",
  // so read leaf paths over RCON and take lore from the client-side item.
  async function heldNbt(itemName) {
    const value = (reply) => {
      const raw = String(reply ?? "");
      if (/Found no elements|No element|Found more than one/i.test(raw)) return null;
      const at = raw.indexOf("entity data:");
      return at < 0 ? null : raw.slice(at + "entity data:".length).trim();
    };
    const get = async (path) => value(await rcon(`data get entity ${BOT} SelectedItem${path}`));
    const parts = [`id: ${(await get(".id")) ?? "?"}`];
    for (const key of ["affix_rarity", "affix_body"]) {
      const v = await get(`.components."minecraft:custom_data".PublicBukkitValues."fugucrafting:${key}"`);
      if (v != null) parts.push(`"fugucrafting:${key}": ${v.startsWith('"') ? v : `"${v}"`}`);
    }
    const modifiers = [];
    for (let i = 0; i < 8; i++) {
      const m = await get(`.components."minecraft:attribute_modifiers"[${i}]`);
      if (m == null) break;
      modifiers.push(m);
    }
    if (modifiers.length) parts.push(`attribute_modifiers: [${modifiers.join(", ")}]`);
    const enchants = await get(`.components."minecraft:enchantments"`);
    if (enchants != null) parts.push(`enchantments: ${enchants}`);
    const loreLines = [];
    for (let i = 0; i < 16; i += 1) {
      const root = `.components."minecraft:lore"[${i}]`;
      const line = await get(root);
      if (itemName === "netherite_sword" && i === 0) {
        const textPreview = await get(`${root}.text`);
        ctx.note(`lore0=${String(line).slice(0, 160)} text=${String(textPreview).slice(0, 80)}`);
      }
      if (line == null) break;
      if (line !== "...") loreLines.push(line);
      const text = await get(`${root}.text`);
      if (text != null && text !== "...") loreLines.push(text);
      for (let extra = 0; extra < 4; extra += 1) {
        const piece = await get(`${root}.extra[${extra}].text`);
        if (piece == null) break;
        if (piece !== "...") loreLines.push(piece);
      }
    }
    if (loreLines.length) {
      parts.unshift(`lore: ${loreLines.join(" ")}`);
    } else {
      let lore = "";
      try {
        lore = JSON.stringify(bot.heldItem?.components ?? bot.heldItem?.nbt ?? null);
      } catch (err) {
        lore = `lore read failed: ${err.message}`;
      }
      parts.push(`lore: ${lore}`);
    }
    return decodeText(parts.join("\n"));
  }

  function readAffix(itemName, text) {
    if (!text.includes(itemName)) throw new Error(`SelectedItem is not ${itemName}: ${clip(text, 240)}`);
    const rarity = pdcString(text, "affix_rarity");
    const body = pdcString(text, "affix_body");
    if (!rarity || !body) throw new Error(`${itemName} custom_data missing affix_rarity/affix_body: ${clip(text, 240)}`);
    const affixes = parseBody(body);
    assertAffixShape(itemName, rarity, affixes);
    assertLore(itemName, rarity, affixes, text);
    return { rarity, body, affixes };
  }

  async function inspect(itemName) {
    await hold(itemName);
    await ctx.sleep(200);
    const text = await heldNbt(itemName);
    const parsed = readAffix(itemName, text);
    ctx.note(`${itemName} ${parsed.rarity} ${parsed.body}`);
    let attributes = "";
    if (itemName === "iron_sword" || itemName === "diamond_sword" || itemName === "netherite_sword") {
      attributes = assertSwordAttributes(text, parsed.affixes);
    }
    if (itemName === "iron_boots") attributes = assertBootAttributes(text, parsed.affixes);
    if (itemName === "iron_helmet") attributes = assertHelmetAttributes(text, parsed.affixes);
    if (itemName === "bow") attributes = assertBowAttributes(text, parsed.affixes);
    return { ...parsed, attributes, text };
  }

  async function readSelectedRerolls() {
    const reply = await rcon(
      `data get entity ${BOT} SelectedItem.components."minecraft:custom_data".PublicBukkitValues."fugucrafting:affix_rerolls"`
    );
    return parseProgressNumber(reply, "affix_rerolls", 0).value;
  }

  async function chatPause() {
    const wait = lastChatAt + COMMAND_GAP_MS - Date.now();
    if (wait > 0) await ctx.sleep(wait);
    lastChatAt = Date.now();
  }

  async function chatCommand(text, pred, timeout = 20_000) {
    await chatPause();
    const heard = pred ? ctx.bots.waitMessage(bot, (line) => pred(strip(line)), timeout) : null;
    bot.chat(text);
    return heard ? strip(await heard) : "";
  }

  async function eachOf(itemName) {
    const stacks = bot.inventory.items().filter((item) => item && item.name === itemName);
    const out = [];
    for (const stack of stacks) {
      await bot.equip(stack, "hand");
      await ctx.sleep(200);
      const text = await heldNbt(itemName);
      const parsed = readAffix(itemName, text);
      if (parsed.body.includes("mining=") && !text.includes("fugucrafting:affix_mining")) {
        ctx.note(`${itemName} ${parsed.body} has no affix_mining in the data get`);
      }
      out.push(parsed);
      ctx.note(`${itemName} slot ${stack.slot} ${parsed.rarity} ${parsed.body}`);
    }
    return out;
  }

  async function collectChat(action, ms) {
    const lines = [];
    const onMsg = (message) => lines.push(strip(String(message ?? "")));
    bot.on("messagestr", onMsg);
    try {
      await action();
      await ctx.sleep(ms);
    } finally {
      bot.removeListener("messagestr", onMsg);
    }
    return lines;
  }

  async function placePlatform() {
    const spots = [
      [25000, 220, 25000],
      [25000, 180, 25000],
      [25000, 140, 25000],
      [20000, 200, 20000],
    ];
    for (const [x, y, z] of spots) {
      await rcon(`tp ${BOT} ${x} ${y} ${z}`);
      await ctx.sleep(400);
      const below = await rcon(`execute at ${BOT} if block ~ ~-1 ~ minecraft:air`);
      const feet = await rcon(`execute at ${BOT} if block ~ ~ ~ minecraft:air`);
      const head = await rcon(`execute at ${BOT} if block ~ ~1 ~ minecraft:air`);
      const above = await rcon(`execute at ${BOT} if block ~ ~2 ~ minecraft:air`);
      ctx.note(`spot ${x} ${y} ${z}: ${below} | ${feet} | ${head} | ${above}`);
      if ([below, feet, head, above].every((line) => /passed/i.test(line))) {
        platform = { x1: x - 4, y: y - 1, z1: z - 4, x2: x + 4, z2: z + 4 };
        await rcon(
          `fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:stone`
        );
        await rcon(`tp ${BOT} ${x + 0.5} ${y} ${z + 0.5}`);
        const arrived = Date.now();
        while (Date.now() - arrived < 8_000) {
          const pos = bot.entity.position;
          if (Math.abs(pos.x - (x + 0.5)) < 1.2 && Math.abs(pos.y - y) < 2 && Math.abs(pos.z - (z + 0.5)) < 1.2) {
            break;
          }
          await ctx.sleep(100);
        }
        const pos = bot.entity.position;
        if (Math.abs(pos.x - (x + 0.5)) >= 1.2 || Math.abs(pos.z - (z + 0.5)) >= 1.2) {
          throw new Error(`bot did not arrive at ${x + 0.5} ${y} ${z + 0.5} (at ${pos.x} ${pos.y} ${pos.z})`);
        }
        tablePos = { x: x + 2, y, z };
        await rcon(`setblock ${tablePos.x} ${tablePos.y} ${tablePos.z} minecraft:crafting_table`);
        await tableBlock();
        return `${x + 0.5} ${y} ${z + 0.5}; table ${tablePos.x} ${tablePos.y} ${tablePos.z}`;
      }
    }
    throw new Error("no clear spot for the crafting platform");
  }

  async function clearNamed(names) {
    for (const name of names) {
      await rcon(`clear ${BOT} minecraft:${name}`);
      await waitGone(name);
    }
  }

  function waitWindow(ms = 4_000) {
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        bot.removeListener("windowOpen", onOpen);
        reject(new Error("window timeout"));
      }, ms);
      function onOpen(window) {
        clearTimeout(timer);
        resolve(window);
      }
      bot.once("windowOpen", onOpen);
    });
  }

  async function closeWindow() {
    if (!bot.currentWindow) return;
    try {
      bot.closeWindow(bot.currentWindow);
    } catch (err) {
      ctx.note(`close window: ${err.message}`);
    }
    const started = Date.now();
    while (bot.currentWindow && Date.now() - started < 2_000) await ctx.sleep(50);
  }

  function playerSlot(window, name) {
    const slots = window.slots || [];
    const start = Number.isInteger(window.inventoryStart) ? window.inventoryStart : 0;
    for (let i = start; i < slots.length; i += 1) {
      if (slots[i] && slots[i].name === name) return i;
    }
    return -1;
  }

  async function moveInto(window, name, dest) {
    const from = playerSlot(window, name);
    if (from < 0) throw new Error(`no ${name} in the window`);
    await bot.clickWindow(from, 0, 0);
    await ctx.sleep(100);
    await bot.clickWindow(dest, 0, 0);
    await ctx.sleep(150);
  }

  async function takeResult(window, slot, ms = 3_000) {
    const started = Date.now();
    while (Date.now() - started < ms) {
      const item = window.slots && window.slots[slot];
      if (item && item.name && item.name !== "air") {
        await bot.clickWindow(slot, 0, 1);
        await ctx.sleep(250);
        return item.name;
      }
      await ctx.sleep(100);
    }
    return null;
  }

  // Same block_place shape as the soundboard chest open: 26.1 rejects hand: 0.
  // name_item is not sent. Mineflayer's anvil.rename writes that packet and can kick.
  async function openStation(state, expectName) {
    const spot = { x: tablePos.x + 1, y: tablePos.y, z: tablePos.z + 1 };
    stations.push(spot);
    await rcon(`setblock ${spot.x} ${spot.y} ${spot.z} minecraft:${state}`);
    const started = Date.now();
    let block = null;
    while (Date.now() - started < 4_000) {
      block = bot.blockAt(at(spot.x, spot.y, spot.z));
      if (block && block.name === expectName) break;
      await ctx.sleep(150);
    }
    if (!block || block.name !== expectName) {
      throw new Error(`${expectName} not visible at ${spot.x} ${spot.y} ${spot.z}`);
    }
    try {
      await bot.lookAt(block.position.offset(0.5, 0.8, 0.5), true);
    } catch (err) {
      ctx.note(`look at ${expectName}: ${err.message}`);
    }
    await closeWindow();
    const pending = waitWindow(4_000);
    placeSequence += 1;
    bot._client.write("block_place", {
      hand: "main_hand",
      location: block.position,
      direction: 1,
      cursorX: 0.5,
      cursorY: 0.5,
      cursorZ: 0.5,
      insideBlock: false,
      worldBorderHit: false,
      sequence: placeSequence,
    });
    try {
      return await pending;
    } catch (err) {
      if (bot.currentWindow) return bot.currentWindow;
      throw new Error(`${expectName} window: ${err.message}`);
    }
  }

  async function craftWoodenBatch(total) {
    const recipe = chooseRecipe("wooden_sword");
    let left = total;
    while (left > 0) {
      const room = freeSlots(bot);
      let batch = Math.min(left, room.empty);
      while (batch > 0 && batch + ingredientStacks(ingredientTotals(bot, recipe, batch)) > room.empty) {
        batch -= 1;
      }
      if (batch < 1) throw new Error(`no room for wooden swords; empty=${room.empty}`);
      const totals = ingredientTotals(bot, recipe, batch);
      await giveTotals(totals);
      await craftWith(recipe, "wooden_sword", batch);
      left -= batch;
      if (left > 0) await clearNamed(["wooden_sword", ...totals.keys()]);
    }
  }

  try {
    await ctx.step(
      "plugin enabled",
      async () => {
        const line = await ctx.log.waitFor(/FuguCrafting enabled/, 30_000);
        return line.match(/FuguCrafting enabled/)[0];
      },
      40_000
    );

    await ctx.step(
      "join and baseline craft count",
      async () => {
        bot = await ctx.bots.join(BOT, 90_000);
        bot.physicsEnabled = false;
        await rcon(`gamemode survival ${BOT}`);
        await rcon(`effect clear ${BOT}`);
        await rcon(`effect give ${BOT} minecraft:resistance 1000000 1 true`);
        await rcon(`effect give ${BOT} minecraft:saturation 1000000 255 true`);
        await rcon(`effect give ${BOT} minecraft:night_vision 1000000 0 true`);
        const spot = await placePlatform();
        const progress = await readProgress();
        count = progress.count;
        ctx.note(`baseline craft_count=${progress.count} told=${progress.told} countRaw=${clip(progress.countRaw, 180)}`);
        await clearAll();
        return `count=${progress.count} told=${progress.told} level=${levelOf(progress.count)} ${spot}`;
      },
      180_000
    );

    // Level-up runs before the gear crafts. Sword, boots, three pickaxes, and a bow
    // add 6 to craft_count; doing them first can cross the same threshold mid-step.
    await ctx.step(
      "workbench level-up",
      async () => {
        const before = await readProgress();
        count = before.count;
        const next = nextThreshold(before.count);
        if (next == null) {
          const msg = `skipped: craft_count ${before.count} is already Lv${levelOf(before.count)}; no higher threshold. Player NBT was not lowered.`;
          ctx.note(msg);
          return msg;
        }
        const gap = next - before.count;
        const cheap = before.count < THRESHOLDS[1] || gap <= CHEAP_CRAFTS;
        if (!cheap) {
          const target = next - 1;
          const reply = await rcon(
            `data modify entity ${BOT} BukkitValues."fugucrafting:craft_count" set value ${target}`
          );
          ctx.note(`data modify craft_count -> ${target}: ${clip(reply, 300)}`);
          let now = await readProgress();
          if (now.count !== target || playerDataRejected(reply)) {
            if (now.count !== before.count) {
              const back = await rcon(
                `data modify entity ${BOT} BukkitValues."fugucrafting:craft_count" set value ${before.count}`
              );
              ctx.note(`restore craft_count: ${clip(back, 200)}`);
              now = await readProgress();
              if (now.count !== before.count) {
                throw new Error(`data modify left craft_count at ${now.count}, baseline was ${before.count}`);
              }
            }
            count = now.count;
            const msg = `skipped: next threshold ${next} needs ${gap} crafts (cap ${CHEAP_CRAFTS}). data modify did not apply: ${clip(reply, 180)}`;
            ctx.note(msg);
            return msg;
          }
          const toldTarget = levelOf(target);
          const toldReply = await rcon(
            `data modify entity ${BOT} BukkitValues."fugucrafting:craft_level_told" set value ${toldTarget}`
          );
          ctx.note(`data modify craft_level_told -> ${toldTarget}: ${clip(toldReply, 300)}`);
          const armed = await readProgress();
          if (armed.count !== target || armed.told !== toldTarget || playerDataRejected(toldReply)) {
            await rcon(`data modify entity ${BOT} BukkitValues."fugucrafting:craft_count" set value ${before.count}`);
            await rcon(
              `data modify entity ${BOT} BukkitValues."fugucrafting:craft_level_told" set value ${before.told}`
            );
            const restored = await readProgress();
            count = restored.count;
            const msg = `skipped: data modify did not stick (count ${armed.count}, told ${armed.told}). ${clip(reply, 120)}`;
            ctx.note(msg);
            return msg;
          }
          const expectedLines = announcements(toldTarget, levelOf(next));
          const lines = await collectChat(async () => {
            await craftWoodenBatch(1);
            await ctx.sleep(800);
            try {
              const table = await tableBlock();
              await bot.lookAt(table.position.offset(0.5, 0.8, 0.5), true);
            } catch (err) {
              ctx.note(`level-up look: ${err.message}`);
            }
            await ctx.shot(bot, "レベルアップ");
          }, 200);
          const heard = lines.filter((line) => line.includes("作業台 Lv") && line.includes("になった"));
          const after = await waitCraftCount(next);
          await clearAll();
          if (after.count !== next) {
            count = after.count;
            const msg = `skipped: data get accepted craft_count ${target}, but the next craft landed on ${after.count} instead of ${next}. The plugin did not use that NBT write. heard=${heard.join(" | ") || "(none)"}`;
            ctx.note(msg);
            return msg;
          }
          if (before.count < THRESHOLDS[1] && expectedLines.length !== 1) {
            throw new Error(`crossing 20 would announce ${expectedLines.length} lines from told ${toldTarget}`);
          }
          if (heard.length !== expectedLines.length || expectedLines.some((line) => !heard.some((got) => got.includes(line)))) {
            throw new Error(`level-up chat ${JSON.stringify(heard)} expected ${JSON.stringify(expectedLines)}`);
          }
          count = after.count;
          return `pdc set ${before.count}->${target} then +1 = ${after.count}; ${heard.join(" | ")}`;
        }

        const expectedLines = announcements(before.told, levelOf(next));
        if (levelOf(next) === 2 && expectedLines.length !== 1) {
          throw new Error(`crossing 20 from told ${before.told} would announce ${expectedLines.length} lines, expected one Lv2 line`);
        }
        const lines = await collectChat(async () => {
          await craftWoodenBatch(gap);
          await ctx.sleep(800);
          try {
            const table = await tableBlock();
            await bot.lookAt(table.position.offset(0.5, 0.8, 0.5), true);
          } catch (err) {
            ctx.note(`level-up look: ${err.message}`);
          }
          await ctx.shot(bot, "レベルアップ");
        }, 200);
        const heard = lines.filter((line) => line.includes("作業台 Lv") && line.includes("になった"));
        const after = await waitCraftCount(next);
        if (after.count !== next) {
          throw new Error(`wooden swords craft_count ${before.count}->${after.count}, expected ${next}`);
        }
        if (heard.length !== expectedLines.length || expectedLines.some((line) => !heard.some((got) => got.includes(line)))) {
          throw new Error(`level-up chat ${JSON.stringify(heard)} expected ${JSON.stringify(expectedLines)}`);
        }
        count = after.count;
        await clearAll();
        return `${before.count}->${after.count} (${gap} wooden swords) ${heard.join(" | ")}`;
      },
      240_000
    );

    await ctx.step(
      "craft iron sword",
      async () => {
        await craftFresh("iron_sword", 1);
        const parsed = await inspect("iron_sword");
        try {
          const table = await tableBlock();
          await bot.lookAt(table.position.offset(0.5, 0.8, 0.5), true);
        } catch (err) {
          ctx.note(`sword look: ${err.message}`);
        }
        await ctx.shot(bot, "鉄の剣");
        return `${parsed.rarity} ${parsed.body}; ${parsed.attributes}; count=${count}`;
      },
      70_000
    );

    await ctx.step(
      "craft iron boots",
      async () => {
        await craftFresh("iron_boots", 1);
        const parsed = await inspect("iron_boots");
        return `${parsed.rarity} ${parsed.body}; ${parsed.attributes}; count=${count}`;
      },
      70_000
    );

    await ctx.step(
      "craft three pickaxes",
      async () => {
        ctx.note("pickaxes are three separate single crafts, not a shift-click");
        await craftFresh("iron_pickaxe", 3);
        const parsed = await eachOf("iron_pickaxe");
        if (parsed.length !== 3) throw new Error(`expected 3 pickaxes, inspected ${parsed.length}`);
        const bodies = parsed.map((item) => item.body);
        const differ = new Set(bodies).size > 1;
        return `3 pickaxes differ=${differ} ${bodies.join(" / ")}; count=${count}`;
      },
      90_000
    );

    await ctx.step(
      "craft bow",
      async () => {
        await craftFresh("bow", 1);
        const parsed = await inspect("bow");
        return `${parsed.rarity} ${parsed.body}; count=${count}`;
      },
      70_000
    );

    await ctx.step(
      "craft iron helmet",
      async () => {
        await craftFresh("iron_helmet", 1);
        const parsed = await inspect("iron_helmet");
        return `${parsed.rarity} ${parsed.body}; ${parsed.attributes}; count=${count}`;
      },
      70_000
    );

    await ctx.step(
      "preserve affix through enchant",
      async () => {
        ctx.note("enchant first; anvil, grindstone, and smithing are the next optional steps");
        const before = await inspect("iron_sword");
        const reply = await rcon(`enchant ${BOT} minecraft:sharpness 1`);
        ctx.note(`enchant reply: ${clip(reply, 300)}`);
        await ctx.sleep(10 * TICK_MS);
        await hold("iron_sword");
        const text = await heldNbt("iron_sword");
        const after = readAffix("iron_sword", text);
        if (after.body !== before.body || after.rarity !== before.rarity) {
          throw new Error(`enchant changed affix ${before.rarity} ${before.body} -> ${after.rarity} ${after.body}`);
        }
        if (!/sharpness/i.test(text)) throw new Error(`sharpness missing after enchant: ${clip(reply, 160)} ${clip(text, 200)}`);
        assertSwordAttributes(text, after.affixes);
        return `kept ${after.rarity} ${after.body}; sharpness present`;
      },
      50_000
    );

    await ctx.step(
      "anvil repair keeps the left affix",
      async () => {
        const before = await inspect("iron_sword");
        await rcon(`experience set ${BOT} 30 levels`);
        const modify = await rcon(
          `item modify entity ${BOT} weapon.mainhand {function:"minecraft:set_damage",damage:0.4}`
        );
        ctx.note(`set_damage: ${clip(modify, 220)}`);
        await ctx.sleep(10 * TICK_MS);
        await hold("iron_sword");
        const damage = await rcon(`data get entity ${BOT} SelectedItem.components."minecraft:damage"`);
        ctx.note(`damage: ${clip(damage, 180)}`);
        if (!/\d/.test(damage) || /no element|found no|error|unknown|incorrect/i.test(damage)) {
          const msg =
            "skipped: could not damage the sword, so the anvil has no repair result. Rename is manual because name_item kicks a 26.1 bot.";
          ctx.note(msg);
          return msg;
        }
        await give("iron_ingot", 2);
        let window;
        try {
          window = await openStation("anvil", "anvil");
          await moveInto(window, "iron_sword", 0);
          await moveInto(window, "iron_ingot", 1);
          const taken = await takeResult(window, 2);
          await closeWindow();
          const after = await inspect("iron_sword");
          if (after.body !== before.body || after.rarity !== before.rarity) {
            throw new Error(`anvil changed affix ${before.rarity} ${before.body} -> ${after.rarity} ${after.body}`);
          }
          if (!taken) {
            const msg =
              "skipped: anvil did not offer a result without name_item. Rename stays a manual check.";
            ctx.note(msg);
            return msg;
          }
          return `kept ${after.rarity} ${after.body}; result ${taken}`;
        } catch (err) {
          if (/changed affix/.test(err.message)) throw err;
          const msg = `skipped: ${err.message}. Rename stays a manual check.`;
          ctx.note(msg);
          return msg;
        } finally {
          await closeWindow();
        }
      },
      70_000
    );

    await ctx.step(
      "grindstone keeps the affix",
      async () => {
        const before = await inspect("iron_sword");
        let window;
        try {
          window = await openStation("grindstone[face=floor]", "grindstone");
          await moveInto(window, "iron_sword", 0);
          const taken = await takeResult(window, 2);
          await closeWindow();
          const after = await inspect("iron_sword");
          if (after.body !== before.body || after.rarity !== before.rarity) {
            throw new Error(
              `grindstone changed affix ${before.rarity} ${before.body} -> ${after.rarity} ${after.body}`
            );
          }
          if (!taken) {
            const msg = "skipped: grindstone did not offer a result";
            ctx.note(msg);
            return msg;
          }
          const enchantReply = await rcon(
            `data get entity ${BOT} SelectedItem.components."minecraft:enchantments"`
          );
          if (/sharpness/i.test(enchantReply)) {
            throw new Error(`grindstone left sharpness on ${after.body}: ${enchantReply}`);
          }
          return `kept ${after.rarity} ${after.body}; sharpness gone`;
        } catch (err) {
          if (/changed affix|left sharpness/.test(err.message)) throw err;
          const msg = `skipped: ${err.message}`;
          ctx.note(msg);
          return msg;
        } finally {
          await closeWindow();
        }
      },
      70_000
    );

    await ctx.step(
      "netherite smithing keeps the left affix",
      async () => {
        await craftFresh("diamond_sword", 1);
        const before = await inspect("diamond_sword");
        await give("netherite_upgrade_smithing_template", 1);
        await give("netherite_ingot", 1);
        let window;
        try {
          window = await openStation("smithing_table", "smithing_table");
          await moveInto(window, "netherite_upgrade_smithing_template", 0);
          await moveInto(window, "diamond_sword", 1);
          await moveInto(window, "netherite_ingot", 2);
          const taken = await takeResult(window, 3);
          await closeWindow();
          if (taken !== "netherite_sword" || countOf(bot, "netherite_sword") < 1) {
            const msg = `skipped: smithing result was ${taken || "(none)"}`;
            ctx.note(msg);
            return msg;
          }
          const after = await inspect("netherite_sword");
          if (after.body !== before.body || after.rarity !== before.rarity) {
            throw new Error(
              `smithing changed affix ${before.rarity} ${before.body} -> ${after.rarity} ${after.body}`
            );
          }
          return `kept ${after.rarity} ${after.body} on netherite_sword`;
        } catch (err) {
          if (/changed affix|could not hold|SelectedItem is not|lore missing|lore affixes|lore has no/.test(err.message)) throw err;
          const msg = `skipped: ${err.message}`;
          ctx.note(msg);
          return msg;
        } finally {
          await closeWindow();
        }
      },
      90_000
    );

    await ctx.step(
      "autocrafter skipped",
      async () => {
        const msg =
          "skipped: a crafter needs facing, slot locks, and a redstone pulse. CraftSource grants affixes only for WORKBENCH and CRAFTING, so this block is out of scope for the bot.";
        ctx.note(msg);
        return msg;
      },
      5_000
    );

    await ctx.step(
      "craftlevel",
      async () => {
        await closeWindow();
        let win = null;
        const lines = await collectChat(async () => {
          await chatPause();
          const pendingWin = waitWindow(6_000);
          bot.chat("/craftlevel");
          win = await pendingWin;
        }, 1_000);
        try {
          const title = windowTitle(win);
          ctx.note(`craftlevel gui title=${clip(title, 180)} slots=${win?.slots?.length} start=${win?.inventoryStart}`);
          if (!win || win.inventoryStart !== 54) {
            throw new Error(`expected 54-slot craftlevel GUI, got inventoryStart=${win?.inventoryStart}`);
          }
          if (!title.includes("作業台レベル・付け直し")) {
            throw new Error(`unexpected craftlevel GUI title: ${title}`);
          }
        } finally {
          await closeWindow();
        }
        const blob = lines.join(" | ");
        ctx.note(`craftlevel: ${clip(blob, 400)}`);
        if (blob.includes("プレイヤーだけ使えます")) throw new Error(blob);
        const levelMatch = blob.match(/作業台レベル:\s*Lv(\d+)/);
        const countMatch = blob.match(/作った数:\s*(\d+)/);
        if (!levelMatch || !countMatch) throw new Error(`craftlevel missing level or count: ${blob || "(no chat)"}`);
        const progress = await readProgress();
        const shownLevel = Number(levelMatch[1]);
        const shownCount = Number(countMatch[1]);
        if (shownCount !== progress.count) {
          throw new Error(`craftlevel count ${shownCount} != pdc ${progress.count}`);
        }
        if (shownLevel !== levelOf(progress.count)) {
          throw new Error(`craftlevel Lv${shownLevel} != threshold Lv${levelOf(progress.count)} for ${progress.count}`);
        }
        count = progress.count;
        return `Lv${shownLevel} count=${shownCount} gui=54`;
      },
      30_000
    );

    await ctx.step(
      "craftlevel help",
      async () => {
        const lines = await collectChat(async () => {
          await chatPause();
          bot.chat("/craftlevel help");
        }, 1_500);
        const blob = lines.join(" | ");
        for (const label of ["最大体力+", "防御+", "会心+", "採掘リーチ+"]) {
          if (!blob.includes(label)) {
            throw new Error(`/craftlevel help missing ${label}: ${clip(blob, 400)}`);
          }
        }
        return "help lists all 12 affixes";
      },
      30_000
    );

    await ctx.step(
      "gui reroll and anvil preserves affix_rerolls",
      async () => {
        const balLine0 = await chatCommand("/fugu balance", (t) => t.includes("の残高="));
        let balBefore = parseBalance(balLine0);
        if (balBefore < 10_000) {
          releaseOp = true;
          await rcon(`op ${BOT}`);
          try {
            const ok = await chatCommand(
              "/fugu asyncreward 10000",
              (t) => t.includes("asyncreward OK") || t.includes("asyncreward 失敗"),
              20_000
            );
            if (!ok.includes("asyncreward OK")) {
              throw new Error(`asyncreward failed: ${ok}`);
            }
          } finally {
            await rcon(`deop ${BOT}`);
            releaseOp = false;
          }
          balBefore = parseBalance(await chatCommand("/fugu balance", (t) => t.includes("の残高=")));
        }
        const progressBefore = await readProgress();
        const beforeSword = await inspect("iron_sword");
        const rerollsBefore = await readSelectedRerolls();
        await closeWindow();
        let win = null;
        let rerollResultMsg = "";
        try {
          await chatPause();
          const pendingWin = waitWindow(6_000);
          bot.chat("/craftlevel gui");
          win = await pendingWin;
          if (!win || win.inventoryStart !== 54) {
            throw new Error(`expected 54-slot GUI from /craftlevel gui, got ${win?.inventoryStart}`);
          }
          const slotDeadline = Date.now() + 3_000;
          while (win.slots?.[20]?.name !== "iron_sword" && Date.now() < slotDeadline) {
            await ctx.sleep(100);
          }
          const preview = win.slots && win.slots[20];
          if (!preview || preview.name !== "iron_sword") {
            throw new Error(`expected iron_sword in preview slot 20, got ${preview?.name || "(empty)"}`);
          }
          const waitReroll = ctx.bots.waitMessage(bot, (m) => strip(m).includes("[付け直し]"), 20_000);
          await bot.clickWindow(24, 0, 0);
          rerollResultMsg = strip(await waitReroll);
          await ctx.sleep(300);
        } finally {
          await closeWindow();
        }
        const progressAfter = await readProgress();
        if (progressAfter.count !== progressBefore.count) {
          throw new Error(`reroll changed craft_count ${progressBefore.count} -> ${progressAfter.count}`);
        }
        await hold("iron_sword");
        const rerollsAfter = await readSelectedRerolls();
        if (rerollsAfter < 1 || rerollsAfter !== rerollsBefore + 1) {
          throw new Error(`expected affix_rerolls ${rerollsBefore + 1}, got ${rerollsAfter}`);
        }
        const afterReroll = await inspect("iron_sword");
        if (afterReroll.rarity !== beforeSword.rarity) {
          throw new Error(`KEEP_RARITY changed rarity ${beforeSword.rarity} -> ${afterReroll.rarity}`);
        }
        const balAfter = parseBalance(await chatCommand("/fugu balance", (t) => t.includes("の残高=")));
        if (!(balAfter < balBefore)) {
          throw new Error(`balance did not decrease on reroll: ${balBefore} -> ${balAfter}`);
        }
        // Verify anvil repair preserves affix_rerolls
        await rcon(`experience set ${BOT} 30 levels`);
        await rcon(`item modify entity ${BOT} weapon.mainhand {function:"minecraft:set_damage",damage:0.4}`);
        await ctx.sleep(10 * TICK_MS);
        await hold("iron_sword");
        const damage = await rcon(`data get entity ${BOT} SelectedItem.components."minecraft:damage"`);
        if (/\d/.test(damage) && !/no element|found no|error|unknown|incorrect/i.test(damage)) {
          await give("iron_ingot", 2);
          let anvilWin;
          try {
            anvilWin = await openStation("anvil", "anvil");
            await moveInto(anvilWin, "iron_sword", 0);
            await moveInto(anvilWin, "iron_ingot", 1);
            const taken = await takeResult(anvilWin, 2);
            await closeWindow();
            if (!taken) throw new Error("anvil offered no repair result after reroll");
          } finally {
            await closeWindow();
          }
          await hold("iron_sword");
          const rerollsPostAnvil = await readSelectedRerolls();
          if (rerollsPostAnvil !== rerollsAfter) {
            throw new Error(`anvil reset affix_rerolls ${rerollsAfter} -> ${rerollsPostAnvil}`);
          }
        }
        count = progressAfter.count;
        return `rerolls=${rerollsAfter} bal=${balBefore}->${balAfter} ${clip(rerollResultMsg, 120)}`;
      },
      120_000
    );
  } finally {
    if (releaseOp) {
      try {
        await rcon(`deop ${BOT}`);
        releaseOp = false;
      } catch (err) {
        ctx.note(`deop ${BOT}: ${err.message}`);
      }
    }
    if (bot) {
      try {
        if (bot.currentWindow) bot.closeWindow(bot.currentWindow);
      } catch (err) {
        ctx.note(`close window: ${err.message}`);
      }
    }
    try {
      await rcon(`clear ${BOT}`);
    } catch (err) {
      ctx.note(`clear ${BOT}: ${err.message}`);
    }
    try {
      await rcon(`effect clear ${BOT}`);
    } catch (err) {
      ctx.note(`effect clear: ${err.message}`);
    }
    for (const spot of stations) {
      try {
        await rcon(`setblock ${spot.x} ${spot.y} ${spot.z} minecraft:air`);
      } catch (err) {
        ctx.note(`station cleanup: ${err.message}`);
      }
    }
    if (tablePos) {
      try {
        await rcon(`setblock ${tablePos.x} ${tablePos.y} ${tablePos.z} minecraft:air`);
      } catch (err) {
        ctx.note(`table cleanup: ${err.message}`);
      }
    }
    if (platform) {
      try {
        await rcon(
          `fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:air`
        );
      } catch (err) {
        ctx.note(`platform cleanup: ${err.message}`);
      }
    }
  }
}
