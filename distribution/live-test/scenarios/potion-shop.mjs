// B-066: /shop 「ポーション」 is buy-only, and a brewing stand turns an awkward potion
// plus one feather into the Fugu low_gravity potion. fugubot1 only.
// Coins use the item-flows path: RCON give of bones, then /shop sell of that stack.
// The shop GUI is clicked like item-flows. PDC is read with RCON data get, like potions.mjs.
// The stand is filled with RCON item replace (data merge is the fallback). Brewing is the
// block tick, about 20s at 400 ticks, not a GUI click.
// Screenshots are the bot's first-person world view plus recent chat. The chest GUI
// itself is not in the PNG. Player commands stay 11s apart. Placed blocks and given
// items are removed on the way out.
// One kind is purchased and brewed. The other twelve are not. fugubot2 and fugubot3 stay out.

import fs from "node:fs";
import path from "node:path";

export const budgetMs = 8 * 60 * 1000;

const BOT = "fugubot1";
const COMMAND_GAP_MS = 11_000;
const KIND = "low_gravity";
const PRICE_COINS = 150;
const PRICE_CENTS = PRICE_COINS * 100;
const CATEGORY = "ポーション";
const BREW_MS = 22_000;
const BREW_TIMEOUT_MS = 45_000;

const BREW_EXPLAIN =
  "Brewing runs on the brewing-stand block tick (400 ticks, about 20s) once fuel, an awkward potion, and the ingredient are in the block entity. " +
  "RCON item replace writes that inventory, so nobody has to open the stand. " +
  "The chunk was forceloaded and fugubot1 was standing beside the stand. " +
  "BrewTime staying at 0 means the stand never accepted the recipe (awkward-potion components, fuel slot, or the feather mix was not registered).";

function strip(text) {
  return String(text ?? "").replace(/§./g, "");
}

function clip(text, max = 240) {
  const flat = String(text ?? "").replace(/\s+/g, " ").trim();
  if (flat.length <= max) return flat;
  return `${flat.slice(0, max)}…`;
}

function unescapeSlashes(text) {
  return String(text).replace(/\\u([0-9a-fA-F]{4})/g, (_, hex) =>
    String.fromCharCode(Number.parseInt(hex, 16))
  );
}

function textOf(value) {
  if (value == null) return "";
  if (typeof value === "string") return value;
  if (typeof value.toString === "function") {
    const plain = value.toString();
    if (plain && plain !== "[object Object]") return plain;
  }
  try {
    return JSON.stringify(value);
  } catch {
    return String(value);
  }
}

function itemBlob(item) {
  if (!item) return "";
  return unescapeSlashes(
    strip(`${item.name || ""} ${textOf(item.displayName)} ${textOf(item.customName)} ${textOf(item.nbt)}`)
  );
}

function formatCents(cents) {
  const sign = cents < 0 ? "-" : "";
  const abs = Math.abs(cents);
  return `${sign}${Math.trunc(abs / 100)}.${String(abs % 100).padStart(2, "0")}`;
}

function parseMajorCents(text) {
  const match = strip(text).match(/残高=([0-9]+)(?:\.([0-9]+))?/);
  if (!match) throw new Error(`no balance in: ${clip(strip(text), 180)}`);
  const whole = Number(match[1]);
  const frac = match[2] || "";
  const padded = `${frac}00`.slice(0, 2);
  let cents = whole * 100 + Number(padded);
  if (frac[2] && Number(frac[2]) >= 5) cents += 1;
  return cents;
}

function countItem(bot, name) {
  return bot.inventory
    .items()
    .filter((item) => item && item.name === name)
    .reduce((sum, item) => sum + item.count, 0);
}

function parsePrices(text) {
  const prices = new Map();
  const re = /(minecraft:[a-z0-9_]+)=([0-9.]+)\s+v(\d+)/g;
  let match;
  while ((match = re.exec(text))) {
    prices.set(match[1], { price: Number(match[2]), version: Number(match[3]) });
  }
  return prices;
}

function parseShopCategories(text) {
  const lines = text.split(/\r?\n/);
  const cats = [];
  let inCategories = false;
  let current = null;
  let inItems = false;
  for (const line of lines) {
    if (!inCategories) {
      if (line === "categories:") inCategories = true;
      continue;
    }
    if (line.length > 0 && !line.startsWith(" ") && !line.startsWith("#")) break;
    const cat = line.match(/^  ([A-Za-z0-9_-]+):\s*$/);
    if (cat) {
      current = { id: cat[1], items: [] };
      cats.push(current);
      inItems = false;
      continue;
    }
    if (!current) continue;
    if (/^    items:\s*$/.test(line)) {
      inItems = true;
      continue;
    }
    if (!inItems) continue;
    const item = line.match(/^      - ([A-Z0-9_]+)\s*$/);
    if (item) current.items.push(item[1]);
    else if (/^    [A-Za-z0-9_]/.test(line)) inItems = false;
  }
  return cats;
}

function sectionEnabled(text, name) {
  const lines = text.split(/\r?\n/);
  let inSection = false;
  for (const line of lines) {
    if (!inSection) {
      if (line === `${name}:`) inSection = true;
      continue;
    }
    if (line.length > 0 && !line.startsWith(" ") && !line.startsWith("#")) break;
    const match = line.match(/^  enabled:\s*(true|false)\s*$/);
    if (match) return match[1] === "true";
  }
  return true;
}

function topScalar(text, key) {
  for (const line of text.split(/\r?\n/)) {
    const match = line.match(new RegExp(`^${key}:\\s*([^#]+)`));
    if (match) return match[1].trim().replace(/^["']|["']$/g, "");
  }
  return null;
}

function potionTitle(text) {
  const lines = text.split(/\r?\n/);
  let inSection = false;
  for (const line of lines) {
    if (!inSection) {
      if (line === "potions:") inSection = true;
      continue;
    }
    if (line.length > 0 && !line.startsWith(" ") && !line.startsWith("#")) break;
    const match = line.match(/^  title:\s*(.+?)\s*$/);
    if (match) return match[1].trim().replace(/^["']|["']$/g, "");
  }
  return null;
}

function readKinds(text) {
  const lines = text.split(/\r?\n/);
  const kinds = [];
  let inKinds = false;
  let current = null;
  for (const line of lines) {
    if (!inKinds) {
      if (line === "kinds:") inKinds = true;
      continue;
    }
    if (line.length > 0 && !line.startsWith(" ") && !line.startsWith("#")) break;
    const id = line.match(/^  ([a-z0-9_]+):\s*$/);
    if (id) {
      current = { id: id[1], enabled: true, price: null, ingredient: "" };
      kinds.push(current);
      continue;
    }
    if (!current) continue;
    const enabled = line.match(/^    enabled:\s*(true|false)\s*$/);
    if (enabled) current.enabled = enabled[1] === "true";
    const price = line.match(/^    shop-price:\s*(-?\d+)\s*$/);
    if (price) current.price = Number(price[1]);
    const ingredient = line.match(/^    brew-ingredient:\s*([A-Za-z0-9_]+)\s*$/);
    if (ingredient) current.ingredient = ingredient[1].toLowerCase();
  }
  return kinds;
}

function readServerFile(rel) {
  const home = process.env.FUGU_SERVER;
  if (!home) return null;
  const file = path.join(home, rel);
  if (!fs.existsSync(file)) return null;
  return fs.readFileSync(file, "utf8").replace(/^\uFEFF/, "");
}

function waitWindow(bot, ms = 15_000) {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      bot.removeListener("windowOpen", onOpen);
      reject(new Error("shop window timeout"));
    }, ms);
    function onOpen(window) {
      clearTimeout(timer);
      resolve(window);
    }
    bot.once("windowOpen", onOpen);
  });
}

function findSlot(window, name, minCount, from) {
  const slots = window.slots || [];
  for (let i = from; i < slots.length; i += 1) {
    const slot = slots[i];
    if (slot && slot.name === name && slot.count >= minCount) return i;
  }
  return -1;
}

function findLabel(window, text, from = 0, to = 45) {
  const slots = window.slots || [];
  const end = Math.min(to, slots.length);
  for (let i = from; i < end; i += 1) {
    if (itemBlob(slots[i]).includes(text)) return i;
  }
  return -1;
}

function slotDump(window, from, to) {
  const slots = window.slots || [];
  const end = Math.min(to, slots.length);
  const names = [];
  for (let i = from; i < end; i += 1) {
    if (!slots[i]) continue;
    names.push(`${i}:${slots[i].name}:${clip(itemBlob(slots[i]), 36)}`);
  }
  return names.join(" | ") || "(empty)";
}

function countNamed(window, name, from, to) {
  const slots = window.slots || [];
  const end = Math.min(to, slots.length);
  let count = 0;
  for (let i = from; i < end; i += 1) {
    if (slots[i] && slots[i].name === name) count += 1;
  }
  return count;
}

function checkPassed(text) {
  const raw = String(text ?? "");
  if (/unknown|incorrect|expected whitespace|not a valid|error:/i.test(raw)) {
    return { ok: false, badSyntax: true };
  }
  const ok = /passed|成功/i.test(raw) && !/failed|失敗/i.test(raw);
  return { ok, badSyntax: false };
}

function brewTimeOf(text) {
  const match = String(text).match(/(?:BrewTime|brew_time):\s*(-?\d+)/i);
  return match ? Number(match[1]) : null;
}

function fuelOf(text) {
  const match = String(text).match(/\b(?:Fuel|fuel):\s*(-?\d+)/i);
  return match ? Number(match[1]) : null;
}

function fuguKind(text, kind) {
  const raw = String(text ?? "");
  if (!raw.includes(kind)) return false;
  return /fugupotions:kind|fugu_potions:kind|PublicBukkitValues|custom_data/.test(raw);
}

function isSplash(text) {
  return /minecraft:splash_potion|minecraft:lingering_potion/.test(String(text ?? ""));
}

function isDrinkablePotion(text) {
  const raw = String(text ?? "");
  if (isSplash(raw)) return false;
  return /minecraft:potion(?![a-z0-9_])/.test(raw);
}

function componentCount(text, itemId) {
  const id = itemId.replace("minecraft:", "");
  const body = String(text ?? "");
  const re = new RegExp(
    `minecraft:${id}[\\s\\S]{0,80}?\\bcount:\\s*(\\d+)|\\bcount:\\s*(\\d+)[\\s\\S]{0,80}?minecraft:${id}`,
    "i"
  );
  const match = body.match(re);
  if (!match) return null;
  return Number(match[1] || match[2]);
}

function around(text, needle, radius = 90) {
  const raw = String(text ?? "");
  const at = raw.indexOf(needle);
  if (at < 0) return "";
  return clip(raw.slice(Math.max(0, at - radius), at + needle.length + radius), 220);
}

function lastNumber(text) {
  const raw = String(text ?? "");
  if (!/gravity/i.test(raw)) return null;
  if (/no such|unknown attribute|not found|can't|cannot/i.test(raw)) return null;
  const match = raw.match(/(-?\d+(?:\.\d+)?)\s*$/);
  return match ? Number(match[1]) : null;
}

export async function run(ctx) {
  const lastCmd = new Map();
  const placed = [];
  const loads = [];
  let bot = null;
  let offer = { price: PRICE_COINS, ingredient: "feather", slot: 1, title: CATEGORY, categorySlot: null };

  ctx.note("scope: buy and brew low_gravity only; the other 12 kinds are not exercised");
  ctx.note("scope: fugubot2 and fugubot3 are not joined");
  ctx.note(
    "gunpowder is inserted with item replace, so this step hits the BrewEvent backstop; click, drag, and hopper guards are not on this path"
  );
  ctx.note("screenshots are first-person plus chat; the chest GUI is not drawn into the PNG");

  function overworld(command) {
    return `execute in minecraft:overworld run ${command}`;
  }

  async function rcon(command) {
    return strip(await ctx.rcon.command(command));
  }

  async function pauseCommand() {
    const at = (lastCmd.get(BOT) || 0) + COMMAND_GAP_MS;
    const wait = at - Date.now();
    if (wait > 0) await ctx.sleep(wait);
    lastCmd.set(BOT, Date.now());
  }

  async function openShop(text) {
    await pauseCommand();
    const pending = waitWindow(bot);
    bot.chat(text);
    return pending;
  }

  async function click(slot, button, mode) {
    try {
      await bot.clickWindow(slot, button, mode);
      return "accepted";
    } catch (err) {
      const message = err && err.message ? err.message : String(err);
      ctx.note(`click slot=${slot} button=${button} mode=${mode}: ${message}`);
      return message;
    }
  }

  function closeWindow() {
    const window = bot && bot.currentWindow;
    if (!window) return;
    try {
      bot.closeWindow(window);
    } catch {
      // already closed
    }
  }

  async function balance() {
    await pauseCommand();
    const heard = ctx.bots.waitMessage(bot, (line) => strip(line).includes("の残高="), 20_000);
    bot.chat("/fugu balance");
    const line = strip(await heard);
    const cents = parseMajorCents(line);
    ctx.note(`balance ${formatCents(cents)} (${clip(line, 140)})`);
    return cents;
  }

  async function waitCount(name, min, ms = 8_000) {
    const deadline = Date.now() + ms;
    let have = 0;
    while (Date.now() < deadline) {
      have = countItem(bot, name);
      if (have >= min) return have;
      await ctx.sleep(200);
    }
    throw new Error(`${name}=${have} want>=${min}`);
  }

  async function waitEmpty(ms = 8_000) {
    const deadline = Date.now() + ms;
    while (Date.now() < deadline) {
      if (bot.inventory.items().length === 0) return;
      await ctx.sleep(200);
    }
    const left = bot.inventory.items().map((item) => `${item.name}x${item.count}`).join(",");
    throw new Error(`inventory not empty: ${left}`);
  }

  // A whole-block `data get` comes back collapsed to "..." once items carry lore,
  // so read short paths and rebuild a flat text for the parsers below.
  async function blockData(pos) {
    const value = (reply) => {
      const raw = String(reply ?? "");
      if (/Found no elements|No element|Found more than one/i.test(raw)) return null;
      const at = raw.indexOf("block data:");
      return at < 0 ? null : raw.slice(at + "block data:".length).trim();
    };
    const get = async (path) => value(await rcon(overworld(`data get block ${pos} ${path}`)));
    const parts = [];
    const brew = await get("BrewTime");
    if (brew != null) parts.push(`BrewTime: ${brew.replace(/[^0-9-]/g, "")}`);
    const fuel = await get("Fuel");
    if (fuel != null) parts.push(`Fuel: ${fuel.replace(/[^0-9-]/g, "")}`);
    for (let slot = 0; slot <= 4; slot++) {
      const id = await get(`Items[{Slot:${slot}b}].id`);
      if (id == null) continue;
      const count = await get(`Items[{Slot:${slot}b}].count`);
      const potion = await get(`Items[{Slot:${slot}b}].components."minecraft:potion_contents"`);
      const custom = await get(`Items[{Slot:${slot}b}].components."minecraft:custom_data"`);
      parts.push(
        `{Slot: ${slot}b, id: ${id}, count: ${String(count ?? "1").replace(/[^0-9]/g, "")}` +
          (potion ? `, potion_contents: ${potion}` : "") +
          (custom ? `, custom_data: ${custom}` : "") +
          "}"
      );
    }
    return parts.join(" | ");
  }

  async function itemsCheck(pos, slot, itemExpr) {
    const reply = await rcon(overworld(`execute if items block ${pos} ${slot} ${itemExpr}`));
    const result = checkPassed(reply);
    return { ...result, reply };
  }

  async function exactStack(pos, slot, itemId) {
    const one = await itemsCheck(pos, slot, `${itemId}[count=1]`);
    const two = await itemsCheck(pos, slot, `${itemId}[count=2]`);
    ctx.note(`${slot} ${itemId} count=1 ${one.ok} count=2 ${two.ok} ${clip(one.reply, 100)}`);
    if (one.badSyntax || two.badSyntax) return null;
    if (one.ok && !two.ok) return 1;
    if (!one.ok && !two.ok) return 0;
    if (two.ok) return 2;
    return null;
  }

  function stocked(data) {
    const awkward = /awkward/i.test(data);
    const feather = /minecraft:feather/.test(data);
    const powder = /minecraft:blaze_powder/.test(data);
    const fuel = fuelOf(data);
    return { awkward, feather, fueled: powder || (fuel != null && fuel > 0), fuel };
  }

  async function pollBlock(pos, done) {
    const started = Date.now();
    let lastTime = null;
    let minTime = null;
    let sawDrop = false;
    let sawReset = false;
    let data = "";
    let time = null;
    while (Date.now() - started < BREW_TIMEOUT_MS) {
      data = await blockData(pos);
      time = brewTimeOf(data);
      if (time != null) {
        if (minTime == null || time < minTime) minTime = time;
        if (lastTime != null && time < lastTime) sawDrop = true;
        // The opening 0 → 400 jump is the brew starting. A reset counts only after a countdown.
        if (sawDrop && lastTime != null && time > lastTime + 20) sawReset = true;
        lastTime = time;
      }
      const state = {
        data,
        time,
        minTime,
        sawDrop,
        sawReset,
        elapsed: Date.now() - started,
      };
      if (done(state)) return state;
      await ctx.sleep(2_000);
    }
    data = await blockData(pos);
    time = brewTimeOf(data);
    return {
      data,
      time,
      minTime,
      sawDrop,
      sawReset,
      elapsed: Date.now() - started,
      timeout: true,
    };
  }

  async function isAir(x, y, z) {
    const reply = await rcon(overworld(`execute if block ${x} ${y} ${z} minecraft:air`));
    return /passed|成功/i.test(reply) && !/failed|失敗/i.test(reply);
  }

  async function putBlock(x, y, z, block) {
    const reply = await rcon(overworld(`setblock ${x} ${y} ${z} ${block}`));
    ctx.note(`setblock ${x} ${y} ${z} ${block}: ${clip(reply, 140)}`);
    if (!/changed the block/i.test(reply)) throw new Error(`setblock failed: ${clip(reply, 180)}`);
    placed.push({ x, y, z });
  }

  async function lookAtBlock(block) {
    try {
      const Vec = bot.entity.position.constructor;
      await bot.lookAt(new Vec(block.x + 0.5, block.y + 0.5, block.z + 0.5), true);
    } catch (err) {
      ctx.note(`look: ${err.message}`);
    }
  }

  async function ensureCategory() {
    let window = bot.currentWindow;
    if (!window || findLabel(window, "低重力") < 0) {
      closeWindow();
      await ctx.sleep(300);
      window = await openShop("/shop");
      await ctx.sleep(700);
      const home = bot.currentWindow || window;
      let slot = findLabel(home, offer.title);
      if (slot < 0 && offer.categorySlot != null) slot = offer.categorySlot;
      if (slot < 0) throw new Error(`shop home has no ${offer.title} [${slotDump(home, 0, 45)}]`);
      await click(slot, 0, 0);
      const listed = Date.now() + 8_000;
      while (Date.now() < listed) {
        window = bot.currentWindow || home;
        if (findLabel(window, "低重力") >= 0) return window;
        await ctx.sleep(200);
      }
      throw new Error(`potion list did not open [${slotDump(bot.currentWindow || home, 0, 45)}]`);
    }
    return bot.currentWindow || window;
  }

  try {
    await ctx.step(
      "plugins up",
      async () => {
        const potionsLine = await ctx.log.waitFor(/FuguPotions enabled mixes=(\d+) kinds=(\d+)/, 30_000);
        const shopLine = await ctx.log.waitFor(/FuguServerShop enabled[^\r\n]*potions=(\d+)/, 30_000);
        const mixes = potionsLine.match(/mixes=(\d+)/);
        const kinds = potionsLine.match(/kinds=(\d+)/);
        const potionCount = shopLine.match(/potions=(\d+)/);
        if (!mixes || Number(mixes[1]) !== 13) {
          throw new Error(`FuguPotions mixes=${mixes && mixes[1]} expected 13: ${clip(potionsLine, 220)}`);
        }
        if (!kinds || Number(kinds[1]) !== 13) {
          throw new Error(`FuguPotions kinds=${kinds && kinds[1]} expected 13: ${clip(potionsLine, 220)}`);
        }
        if (!potionCount) {
          throw new Error(`FuguServerShop log has no potions= count (stage B-066): ${clip(shopLine, 240)}`);
        }
        if (Number(potionCount[1]) !== 13) {
          throw new Error(`shop potions=${potionCount[1]} expected 13: ${clip(shopLine, 240)}`);
        }
        const listed = await rcon("plugins");
        if (!listed.includes("FuguPotions") || !listed.includes("FuguServerShop")) {
          throw new Error(`plugins list is missing FuguPotions or FuguServerShop: ${clip(listed, 240)}`);
        }
        const potionCfg = readServerFile(path.join("plugins", "FuguPotions", "config.yml"));
        const shopCfg = readServerFile(path.join("plugins", "FuguServerShop", "config.yml"));
        if (!potionCfg || !shopCfg) {
          ctx.note("server potion or shop config was not read; expecting defaults 150 coins and feather");
        } else {
          const scale = Number(topScalar(shopCfg, "currency-scale") ?? "2");
          if (scale !== 2) throw new Error(`currency-scale is ${scale}, expected 2`);
          const title = potionTitle(shopCfg) || CATEGORY;
          if (title !== CATEGORY) throw new Error(`potion category title is ${title}`);
          const parsed = readKinds(potionCfg);
          let slot = 1;
          let price = PRICE_COINS;
          let ingredient = "feather";
          if (parsed.length === 0) {
            ctx.note("FuguPotions config has no kinds section; plugin defaults are 150 and feather");
          } else {
            const row = parsed.find((kind) => kind.id === KIND);
            if (!row) throw new Error("FuguPotions config has no low_gravity entry");
            if (row.price == null) row.price = PRICE_COINS;
            if (!row.ingredient) row.ingredient = "feather";
            if (!row.enabled || row.price < 1) throw new Error("low_gravity is disabled or has no shop price");
            if (row.price !== PRICE_COINS) throw new Error(`low_gravity shop-price is ${row.price}, expected 150`);
            if (row.ingredient !== "feather") {
              throw new Error(`low_gravity brew-ingredient is ${row.ingredient}, expected feather`);
            }
            const enabled = parsed.filter((kind) => kind.enabled && (kind.price == null || kind.price > 0));
            slot = enabled.findIndex((kind) => kind.id === KIND);
            if (slot < 0) throw new Error("low_gravity is not in the priced kind list");
            price = row.price;
            ingredient = row.ingredient;
          }
          const cats = parseShopCategories(shopCfg);
          let categorySlot = cats.length;
          if (sectionEnabled(shopCfg, "bags")) categorySlot += 1;
          if (sectionEnabled(shopCfg, "tickets")) categorySlot += 1;
          offer = { price, ingredient, slot, title, categorySlot };
          ctx.note(
            `config price=${price} ingredient=${ingredient} listSlot=${slot} categorySlot=${categorySlot} categories=${cats.length}`
          );
        }
        return `mixes=13 kinds=13 shopPotions=13 category=${offer.title}`;
      },
      40_000
    );

    await ctx.step(
      "join fugubot1",
      async () => {
        bot = await ctx.bots.join(BOT, 90_000);
        bot.physicsEnabled = false;
        await ctx.sleep(1_000);
        const mode = await rcon(`gamemode survival ${BOT}`);
        await rcon(`effect clear ${BOT}`);
        await rcon(`fugupotion clear ${BOT}`);
        ctx.note(`gamemode: ${clip(mode, 120)}`);
        return `${BOT} survival`;
      },
      100_000
    );

    await ctx.step(
      "fund coins",
      async () => {
        await rcon(`clear ${BOT}`);
        await waitEmpty();
        let bonePrice = null;
        const priced = await rcon("fuguai prices");
        const bone = parsePrices(priced).get("minecraft:bone");
        if (bone && bone.price > 0) bonePrice = bone.price;
        else ctx.note(`bone missing from fuguai prices: ${clip(priced, 160)}`);
        const unit = bonePrice != null ? bonePrice * 0.75 : 0.75;
        const stacks = Math.min(8, Math.max(1, Math.ceil(220 / (unit * 64))));
        ctx.note(`bone price=${bonePrice == null ? "fallback" : bonePrice} sellGuess=${unit} stacks=${stacks}`);
        for (let i = 0; i < stacks; i += 1) {
          const reply = await rcon(`give ${BOT} minecraft:bone 64`);
          ctx.note(`give bone ${i + 1}: ${clip(reply, 140)}`);
        }
        const have = await waitCount("bone", stacks * 64, 12_000);
        const window = await openShop("/shop sell");
        await ctx.sleep(700);
        let sold = 0;
        for (let n = 0; n < stacks; n += 1) {
          const current = bot.currentWindow || window;
          const start = Number.isFinite(current.inventoryStart) ? current.inventoryStart : 54;
          const slot = findSlot(current, "bone", 1, start);
          if (slot < 0) throw new Error(`bone not in sell window [${slotDump(current, start, start + 36)}]`);
          let line = "";
          for (let attempt = 1; attempt <= 2; attempt += 1) {
            const heard = ctx.bots.waitMessage(
              bot,
              (text) => /売却|買い取れ|売却に失敗|処理中|価格が更新/.test(strip(text)),
              20_000
            );
            await click(slot, 0, 1);
            line = strip(await heard);
            ctx.note(`bone sell ${n + 1}: ${clip(line, 180)}`);
            if (!line.includes("処理中")) break;
            await ctx.sleep(700);
          }
          if (!line.includes("売却:") || line.includes("失敗")) throw new Error(`bone sell refused: ${line}`);
          sold += 1;
          await ctx.sleep(500);
        }
        closeWindow();
        await ctx.sleep(300);
        const cents = await balance();
        if (cents < PRICE_CENTS) {
          throw new Error(
            `balance ${formatCents(cents)} is under ${formatCents(PRICE_CENTS)} after selling ${sold} bone stacks`
          );
        }
        return `sold ${sold} bone stacks (had ${have}); balance ${formatCents(cents)}`;
      },
      120_000
    );

    await ctx.step(
      "potion category",
      async () => {
        const window = await openShop("/shop");
        await ctx.sleep(700);
        const home = bot.currentWindow || window;
        const byName = findLabel(home, offer.title);
        const slot = byName >= 0 ? byName : offer.categorySlot;
        ctx.note(
          `home title=${clip(textOf(home.title), 80)} labelSlot=${byName} computed=${offer.categorySlot} [${slotDump(home, 0, 45)}]`
        );
        if (slot == null || slot < 0) throw new Error(`shop home has no ${offer.title}`);
        await click(slot, 0, 0);
        const deadline = Date.now() + 8_000;
        let list = home;
        let lowSlot = -1;
        while (Date.now() < deadline) {
          list = bot.currentWindow || home;
          lowSlot = findLabel(list, "低重力");
          if (lowSlot >= 0) break;
          await ctx.sleep(200);
        }
        if (lowSlot < 0) throw new Error(`opened category is not potions [${slotDump(list, 0, 45)}]`);
        const listed = countNamed(list, "potion", 0, 45);
        if (listed !== 13) {
          throw new Error(`potion category lists ${listed}, expected 13 [${slotDump(list, 0, 45)}]`);
        }
        await ctx.shot(bot, "ポーション分類");
        offer.slot = lowSlot;
        return `category ${offer.title} at slot ${slot}; low_gravity at ${lowSlot}; listed=13`;
      },
      40_000
    );

    let afterBuy = null;
    await ctx.step(
      "buy low_gravity",
      async () => {
        const before = await balance();
        const list = await ensureCategory();
        const slot = findLabel(list, "低重力");
        if (slot < 0) throw new Error(`low_gravity left the potion page [${slotDump(list, 0, 45)}]`);
        const beforeCount = countItem(bot, "potion");
        const heard = ctx.bots.waitMessage(
          bot,
          (text) => /購入|残高が足り|購入できません|この品は購入|この品は買い取れ|価格が更新/.test(strip(text)),
          20_000
        );
        await ctx.sleep(500);
        await click(slot, 0, 0);
        const line = strip(await heard);
        if (!line.includes("購入") || !line.includes("低重力")) throw new Error(`buy refused: ${line}`);
        if (!line.includes("150.00")) throw new Error(`buy text is not 150.00: ${line}`);
        if (!/[×x]\s*1(?!\d)/.test(line)) throw new Error(`buy qty is not 1: ${line}`);
        const have = await waitCount("potion", beforeCount + 1);
        if (have !== beforeCount + 1) throw new Error(`potion count ${beforeCount} -> ${have}`);
        if (countItem(bot, "splash_potion") > 0 || countItem(bot, "lingering_potion") > 0) {
          throw new Error("shop gave a splash or lingering potion");
        }
        closeWindow();
        await ctx.sleep(400);
        const held = bot.inventory.items().find((item) => item && item.name === "potion");
        if (held) {
          try {
            await bot.equip(held, "hand");
          } catch (err) {
            ctx.note(`equip for pdc: ${err.message}`);
          }
          await ctx.sleep(400);
        }
        const selected = await rcon(`data get entity ${BOT} SelectedItem.id`);
        const custom = await rcon(`data get entity ${BOT} SelectedItem.components."minecraft:custom_data"`);
        const pdc = `${selected}\n${custom}`;
        ctx.note(`pdc: ${around(pdc, KIND) || clip(pdc, 220)}`);
        if (!fuguKind(pdc, KIND)) throw new Error(`bought potion has no Fugu PDC kind ${KIND}: ${clip(pdc, 300)}`);
        if (isSplash(pdc)) throw new Error("bought potion PDC read is a splash or lingering potion");
        if (!isDrinkablePotion(pdc)) throw new Error(`bought item id is not minecraft:potion: ${clip(pdc, 240)}`);
        afterBuy = await balance();
        const delta = afterBuy - before;
        if (delta !== -PRICE_CENTS) {
          throw new Error(`balance delta ${formatCents(delta)} expected ${formatCents(-PRICE_CENTS)} (${formatCents(before)} -> ${formatCents(afterBuy)})`);
        }
        return `${clip(line, 180)}; delta ${formatCents(delta)}; pdc ${KIND}`;
      },
      90_000
    );

    await ctx.step(
      "sell refused",
      async () => {
        const beforeCount = countItem(bot, "potion");
        if (beforeCount < 1) throw new Error("no potion left to try selling");
        const before = afterBuy == null ? await balance() : afterBuy;
        const window = await openShop("/shop sell");
        await ctx.sleep(700);
        const current = bot.currentWindow || window;
        const start = Number.isFinite(current.inventoryStart) ? current.inventoryStart : 54;
        const slot = findSlot(current, "potion", 1, start);
        if (slot < 0) throw new Error(`held potion not in sell window [${slotDump(current, start, start + 36)}]`);
        ctx.note(`sell click player slot=${slot} start=${start}`);
        let line = "";
        for (let attempt = 1; attempt <= 2; attempt += 1) {
          const heard = ctx.bots.waitMessage(
            bot,
            (text) => /買い取れ|売却|処理中|価格が更新/.test(strip(text)),
            20_000
          );
          await click(slot, 0, 0);
          line = strip(await heard);
          ctx.note(`potion sell ${attempt}: ${clip(line, 180)}`);
          if (!line.includes("処理中")) break;
          await ctx.sleep(700);
        }
        if (!line.includes("この品は買い取れません")) throw new Error(`sell was not refused: ${line}`);
        const afterCount = countItem(bot, "potion");
        if (afterCount !== beforeCount) throw new Error(`potion count ${beforeCount} -> ${afterCount}`);
        closeWindow();
        const after = await balance();
        const delta = after - before;
        if (delta !== 0) {
          throw new Error(`sell changed balance by ${formatCents(delta)} (${formatCents(before)} -> ${formatCents(after)})`);
        }
        afterBuy = after;
        return `${line}; delta ${formatCents(delta)}; potions ${afterCount}`;
      },
      70_000
    );

    await ctx.step(
      "brew feather",
      async () => {
        const spots = [
          [16000, 220, 16000],
          [17000, 200, 17000],
          [18000, 180, 18000],
          [25000, 220, 25000],
        ];
        let site = null;
        for (const [x, y, z] of spots) {
          const feet = await isAir(x, y + 1, z);
          const head = await isAir(x, y + 2, z);
          const floor = await isAir(x, y, z);
          const standAir = await isAir(x + 1, y + 1, z);
          ctx.note(`spot ${x} ${y} ${z}: floor=${floor} feet=${feet} head=${head} stand=${standAir}`);
          if (floor && feet && head && standAir) {
            site = { x, y, z };
            break;
          }
        }
        if (!site) throw new Error("no clear spot for the brewing stand");
        const load = await rcon(overworld(`forceload add ${site.x} ${site.z}`));
        ctx.note(`forceload: ${clip(load, 140)}`);
        loads.push({ x: site.x, z: site.z });
        await putBlock(site.x, site.y, site.z, "minecraft:barrier");
        const stand = { x: site.x + 1, y: site.y + 1, z: site.z };
        await putBlock(stand.x, stand.y, stand.z, "minecraft:brewing_stand");
        const pos = `${stand.x} ${stand.y} ${stand.z}`;
        const tp = await rcon(overworld(`tp ${BOT} ${site.x + 0.5} ${site.y + 1} ${site.z + 0.5}`));
        ctx.note(`tp: ${clip(tp, 140)}`);
        const arrived = Date.now() + 15_000;
        while (Date.now() < arrived) {
          const at = bot.entity && bot.entity.position;
          if (at && Math.abs(at.x - (site.x + 0.5)) < 3 && Math.abs(at.z - (site.z + 0.5)) < 3) break;
          await ctx.sleep(250);
        }
        const here = bot.entity && bot.entity.position;
        if (!here || Math.abs(here.x - (site.x + 0.5)) >= 3) throw new Error(`teleport failed: ${clip(tp, 160)}`);
        await ctx.sleep(500);

        const bottleCmds = [
          `item replace block ${pos} container.0 with minecraft:potion[potion_contents={potion:"minecraft:awkward"}] 1`,
          `item replace block ${pos} container.0 with minecraft:potion[minecraft:potion_contents={potion:"minecraft:awkward"}] 1`,
          `data merge block ${pos} {Items:[{Slot:0b,id:"minecraft:potion",count:1,components:{"minecraft:potion_contents":{potion:"minecraft:awkward"}}},{Slot:3b,id:"minecraft:feather",count:1},{Slot:4b,id:"minecraft:blaze_powder",count:1}]}`,
        ];
        let ready = null;
        for (let i = 0; i < bottleCmds.length; i += 1) {
          if (i < 2) {
            const fuel = await rcon(overworld(`item replace block ${pos} container.4 with minecraft:blaze_powder 1`));
            const ingredient = await rcon(overworld(`item replace block ${pos} container.3 with minecraft:feather 1`));
            ctx.note(`fuel: ${clip(fuel, 140)}`);
            ctx.note(`feather: ${clip(ingredient, 140)}`);
          }
          const reply = await rcon(overworld(bottleCmds[i]));
          ctx.note(`fill ${i + 1}: ${clip(reply, 180)}`);
          await ctx.sleep(300);
          const data = await blockData(pos);
          ready = stocked(data);
          ctx.note(
            `stand awkward=${ready.awkward} feather=${ready.feather} fueled=${ready.fueled} fuel=${ready.fuel} ${around(data, "awkward") || clip(data, 180)}`
          );
          if (ready.awkward && ready.feather && ready.fueled) break;
        }
        if (!ready || !ready.awkward || !ready.feather || !ready.fueled) {
          throw new Error(`stand was not filled with awkward potion, feather, and blaze fuel. ${BREW_EXPLAIN}`);
        }
        const brewed = await pollBlock(pos, (state) => fuguKind(state.data, KIND));
        if (!fuguKind(brewed.data, KIND)) {
          throw new Error(
            `brew did not produce ${KIND} in ${brewed.elapsed}ms BrewTime=${brewed.time} min=${brewed.minTime}. ${BREW_EXPLAIN} ${clip(brewed.data, 240)}`
          );
        }
        if (isSplash(brewed.data)) throw new Error("brew result is a splash or lingering potion");
        if (!isDrinkablePotion(brewed.data)) {
          throw new Error(`brew result id is not minecraft:potion: ${clip(brewed.data, 220)}`);
        }
        if (/minecraft:feather/.test(brewed.data)) throw new Error("feather was not consumed by the brew");
        ctx.note(`brew result: ${around(brewed.data, KIND)}`);
        await lookAtBlock(stand);
        await ctx.sleep(300);
        await ctx.shot(bot, "醸造結果");
        offer.standPos = pos;
        offer.stand = stand;
        return `stand ${pos}; ${KIND} after ${brewed.elapsed}ms; feather consumed; BrewTime=${brewed.time}`;
      },
      90_000
    );

    await ctx.step(
      "gunpowder unchanged",
      async () => {
        const pos = offer.standPos;
        if (!pos) throw new Error("no brewing stand from the feather brew");
        let before = await blockData(pos);
        if (!fuguKind(before, KIND)) throw new Error("Fugu potion is not in the stand before gunpowder");
        const fuel = fuelOf(before);
        if (!(fuel > 0) && !/minecraft:blaze_powder/.test(before)) {
          const refuel = await rcon(overworld(`item replace block ${pos} container.4 with minecraft:blaze_powder 1`));
          ctx.note(`refuel: ${clip(refuel, 140)}`);
          await ctx.sleep(400);
          before = await blockData(pos);
        }
        const placedPowder = await rcon(overworld(`item replace block ${pos} container.3 with minecraft:gunpowder 1`));
        ctx.note(`gunpowder replace: ${clip(placedPowder, 160)}`);
        await ctx.sleep(400);
        const armed = await blockData(pos);
        if (!fuguKind(armed, KIND)) {
          throw new Error(`item replace removed the Fugu potion: ${clip(armed, 240)}`);
        }
        if (isSplash(armed)) throw new Error("potion became splash as soon as gunpowder was inserted");
        if (!/minecraft:gunpowder/.test(armed)) {
          throw new Error(`gunpowder is not in the stand: ${clip(armed, 220)}`);
        }
        let countBefore = await exactStack(pos, "container.3", "minecraft:gunpowder");
        if (countBefore == null || countBefore < 1) {
          const parsed = componentCount(armed, "gunpowder");
          if (parsed != null) countBefore = parsed;
        }
        ctx.note(`gunpowder before=${countBefore} BrewTime=${brewTimeOf(armed)} Fuel=${fuelOf(armed)}`);
        const watched = await pollBlock(
          pos,
          (state) => state.elapsed >= BREW_MS && state.sawDrop && (state.time === 0 || state.sawReset)
        );
        if (!watched.sawDrop) {
          throw new Error(
            `gunpowder brew never counted down in ${watched.elapsed}ms BrewTime=${watched.time}. ${BREW_EXPLAIN} ${clip(watched.data, 200)}`
          );
        }
        if (watched.timeout && !(watched.time === 0 || watched.sawReset)) {
          throw new Error(
            `gunpowder brew did not finish in ${watched.elapsed}ms BrewTime=${watched.time} min=${watched.minTime}. ${BREW_EXPLAIN}`
          );
        }
        const after = watched.data;
        if (!fuguKind(after, KIND)) throw new Error(`Fugu ${KIND} PDC left the stand: ${clip(after, 240)}`);
        if (isSplash(after)) throw new Error("gunpowder turned the Fugu potion into a splash or lingering potion");
        if (!isDrinkablePotion(after)) throw new Error(`result id is not minecraft:potion: ${clip(after, 220)}`);
        let countAfter = await exactStack(pos, "container.3", "minecraft:gunpowder");
        if (countAfter == null || (countBefore != null && countAfter !== countBefore)) {
          const parsed = componentCount(after, "gunpowder");
          if (parsed != null) countAfter = parsed;
        }
        ctx.note(`gunpowder after=${countAfter} BrewTime=${watched.time} min=${watched.minTime} reset=${watched.sawReset}`);
        if (countBefore == null || countAfter == null) {
          throw new Error(`could not read gunpowder count before=${countBefore} after=${countAfter}`);
        }
        if (countAfter !== countBefore || countAfter < 1) {
          throw new Error(`gunpowder count ${countBefore} -> ${countAfter}`);
        }
        return `gunpowder ${countBefore}->${countAfter}; still ${KIND}; BrewTime ${watched.minTime}->${watched.time}`;
      },
      80_000
    );

    await ctx.step(
      "drink low_gravity",
      async () => {
        const mode = await rcon(`gamemode survival ${BOT}`);
        ctx.note(`gamemode: ${clip(mode, 100)}`);
        await rcon(`effect clear ${BOT}`);
        await rcon(`fugupotion clear ${BOT}`);
        await ctx.sleep(400);
        const baseRaw = await rcon(`attribute ${BOT} minecraft:gravity get`);
        const base = lastNumber(baseRaw);
        ctx.note(`gravity before: ${clip(baseRaw, 160)}`);
        if (base == null || Math.abs(base - 0.08) > 0.004) {
          throw new Error(`gravity baseline ${base} raw=${clip(baseRaw, 160)}`);
        }
        const item = await (async () => {
          const deadline = Date.now() + 5_000;
          while (Date.now() < deadline) {
            const found = bot.inventory.items().find((it) => it && it.name === "potion");
            if (found) return found;
            await ctx.sleep(100);
          }
          throw new Error("bought potion is not in the inventory");
        })();
        const heard = ctx.bots.waitMessage(bot, (text) => strip(text).includes("低重力になった"), 12_000);
        await bot.equip(item, "hand");
        let consumeNote = "finished";
        try {
          await bot.consume();
        } catch (err) {
          consumeNote = err.message;
        }
        let line = "";
        let messageOk = false;
        try {
          line = strip(await heard);
          messageOk = line.includes("低重力になった");
        } catch (err) {
          ctx.note(`drink chat: ${err.message}; consume=${consumeNote}`);
        }
        await ctx.sleep(400);
        const afterRaw = await rcon(`attribute ${BOT} minecraft:gravity get`);
        const after = lastNumber(afterRaw);
        ctx.note(`gravity after: ${clip(afterRaw, 160)}`);
        const gravityOk = after != null && Math.abs(after - base * 0.5) <= 0.002;
        if (messageOk && after != null && !gravityOk) {
          throw new Error(`chat confirmed low gravity but attribute is ${after} (baseline ${base})`);
        }
        if (!messageOk && !gravityOk) {
          throw new Error(`no low-gravity confirm chat=${line || "(none)"} consume=${consumeNote} gravity=${clip(afterRaw, 140)}`);
        }
        await ctx.shot(bot, "飲用後");
        const gravityText = after == null ? "unread" : String(after);
        return `${messageOk ? line : "chat missed"}; gravity ${base}->${gravityText}`;
      },
      50_000
    );
  } finally {
    try {
      closeWindow();
    } catch (err) {
      ctx.note(`close window: ${err.message}`);
    }
    for (const load of loads) {
      try {
        await ctx.rcon.command(overworld(`forceload add ${load.x} ${load.z}`));
      } catch (err) {
        ctx.note(`forceload cleanup ${load.x} ${load.z}: ${err.message}`);
      }
    }
    if (loads.length) await ctx.sleep(400);
    for (const block of placed) {
      try {
        await ctx.rcon.command(overworld(`setblock ${block.x} ${block.y} ${block.z} minecraft:air`));
      } catch (err) {
        ctx.note(`setblock air ${block.x} ${block.y} ${block.z}: ${err.message}`);
      }
    }
    for (const load of loads) {
      try {
        await ctx.rcon.command(overworld(`forceload remove ${load.x} ${load.z}`));
      } catch (err) {
        ctx.note(`forceload remove ${load.x} ${load.z}: ${err.message}`);
      }
    }
    for (const command of [`fugupotion clear ${BOT}`, `effect clear ${BOT}`, `clear ${BOT}`]) {
      try {
        await ctx.rcon.command(command);
      } catch (err) {
        ctx.note(`cleanup ${command}: ${err.message}`);
      }
    }
  }
}
