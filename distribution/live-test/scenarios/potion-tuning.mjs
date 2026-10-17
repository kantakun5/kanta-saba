// B-085 potion tuning. Parent runs this on the verify server. Do not run from the implementation chat.
// Shop prices are the GUI lore (600.00 / 500.00). Amplify's second drink must not raise the amplifier.
// A 10-block fall under high gravity must hurt more than the same fall without it.
// Wide FOV brews from an awkward potion plus a glass pane.
// Existing plugins/FuguPotions/config.yml is not overwritten by the jar. If shop-price or
// brew-ingredient still show the old numbers, update that file before this scenario.

import fs from "node:fs";
import path from "node:path";

export const budgetMs = 10 * 60 * 1000;

const BOT = "fugubot1";
const COMMAND_GAP_MS = 11_000;
const BREW_TIMEOUT_MS = 45_000;

function strip(text) {
  return String(text ?? "").replace(/§./g, "");
}

function clip(text, max = 240) {
  const flat = String(text ?? "").replace(/\s+/g, " ").trim();
  if (flat.length <= max) return flat;
  return `${flat.slice(0, max)}…`;
}

function lastNumber(text) {
  const nums = String(text).match(/-?\d+(?:\.\d+)?/g);
  if (!nums) return null;
  return Number(nums[nums.length - 1]);
}

function unescapeSlashes(text) {
  return String(text).replace(/\\u([0-9a-fA-F]{4})/g, (_, hex) =>
    String.fromCharCode(Number.parseInt(hex, 16))
  );
}

function textOf(value) {
  if (value == null) return "";
  if (typeof value === "string") return value;
  try {
    return JSON.stringify(value);
  } catch {
    return String(value);
  }
}

function itemBlob(item) {
  if (!item) return "";
  const parts = [item.name, textOf(item.displayName), textOf(item.customName), textOf(item.nbt)];
  if (item.components) parts.push(textOf(item.components));
  if (Array.isArray(item.customLore)) parts.push(item.customLore.map(textOf).join(" "));
  return unescapeSlashes(strip(parts.join(" ")));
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
    names.push(`${i}:${slots[i].name}:${clip(itemBlob(slots[i]), 48)}`);
  }
  return names.join(" | ") || "(empty)";
}

function speedAmplifier(nbt) {
  const text = String(nbt);
  const at = text.indexOf("minecraft:speed");
  if (at < 0) return null;
  const window = text.slice(Math.max(0, at - 160), at + 160);
  const match = window.match(/amplifier:\s*(\d+)/);
  return match ? Number(match[1]) : 0;
}

function readServerFile(rel) {
  const home = process.env.FUGU_SERVER;
  if (!home) return null;
  const file = path.join(home, rel);
  if (!fs.existsSync(file)) return null;
  return fs.readFileSync(file, "utf8").replace(/^\uFEFF/, "");
}

function kindBlock(yml, id) {
  const lines = yml.split(/\r?\n/);
  let inKinds = false;
  let capture = false;
  const out = [];
  for (const line of lines) {
    if (!inKinds) {
      if (line === "kinds:") inKinds = true;
      continue;
    }
    if (line.length > 0 && !line.startsWith(" ") && !line.startsWith("#")) break;
    if (/^  [a-z0-9_]+:\s*$/.test(line)) {
      capture = line === `  ${id}:`;
      continue;
    }
    if (capture) out.push(line);
  }
  return out.join("\n");
}

function tuningValue(yml, key) {
  const match = yml.match(new RegExp(`^  ${key}:\\s*([^#\\n]+)`, "m"));
  return match ? match[1].trim() : null;
}

export async function run(ctx) {
  const bots = {};
  const lastCmd = new Map();
  let platform = null;
  let placed = [];
  let loads = [];
  let difficulty = null;
  let difficultyChanged = false;

  function overworld(command) {
    return `execute in minecraft:overworld run ${command}`;
  }

  async function rcon(command) {
    return strip(await ctx.rcon.command(command));
  }

  async function pauseChat() {
    const at = (lastCmd.get(BOT) || 0) + COMMAND_GAP_MS;
    const wait = at - Date.now();
    if (wait > 0) await ctx.sleep(wait);
    lastCmd.set(BOT, Date.now());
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

  async function openShop(bot) {
    await pauseChat();
    const pending = waitWindow(bot);
    bot.chat("/shop");
    return pending;
  }

  async function click(bot, slot) {
    try {
      await bot.clickWindow(slot, 0, 0);
    } catch (err) {
      ctx.note(`click ${slot}: ${err.message}`);
    }
  }

  function closeWindow(bot) {
    const window = bot && bot.currentWindow;
    if (!window) return;
    try {
      bot.closeWindow(window);
    } catch {
      // already closed
    }
  }

  async function health(name) {
    const raw = await rcon(`data get entity ${name} Health`);
    return { raw, value: lastNumber(raw) };
  }

  async function placePlatform(bot) {
    const spots = [
      [26000, 200, 26000],
      [24000, 180, 24000],
      [22000, 160, 22000],
    ];
    for (const [x, y, z] of spots) {
      await rcon(`tp ${bot.username} ${x} ${y} ${z}`);
      await ctx.sleep(400);
      const below = await rcon(`execute at ${bot.username} if block ~ ~-1 ~ minecraft:air`);
      const feet = await rcon(`execute at ${bot.username} if block ~ ~ ~ minecraft:air`);
      const head = await rcon(`execute at ${bot.username} if block ~ ~1 ~ minecraft:air`);
      if ([below, feet, head].every((line) => /passed/i.test(line))) {
        platform = { x1: x - 3, y: y - 1, z1: z - 3, x2: x + 3, z2: z + 3, x, y, z };
        await rcon(
          `fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:stone`
        );
        await rcon(`tp ${bot.username} ${x + 0.5} ${y} ${z + 0.5}`);
        await ctx.sleep(400);
        return;
      }
    }
    throw new Error("no clear spot for the fall platform");
  }

  async function removePlatform() {
    if (!platform) return;
    await rcon(
      `fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:air`
    );
    platform = null;
  }

  async function fallOnce(bot) {
    if (!platform) throw new Error("platform missing");
    await rcon(`effect clear ${bot.username}`);
    await rcon(`effect give ${bot.username} minecraft:instant_health 1 20 true`);
    await ctx.sleep(400);
    await rcon(`effect clear ${bot.username} minecraft:instant_health`);
    await rcon(`tp ${bot.username} ${platform.x + 0.5} ${platform.y + 1} ${platform.z + 0.5}`);
    await ctx.sleep(500);
    const before = await health(bot.username);
    if (!(before.value > 10)) throw new Error(`health before fall is ${before.raw}`);
    bot.physicsEnabled = true;
    await rcon(`tp ${bot.username} ${platform.x + 0.5} ${platform.y + 1 + 10} ${platform.z + 0.5}`);
    const started = Date.now();
    let after = before;
    while (Date.now() - started < 8_000) {
      after = await health(bot.username);
      if (after.value != null && after.value < before.value - 0.2) break;
      await ctx.sleep(200);
    }
    bot.physicsEnabled = false;
    await rcon(`tp ${bot.username} ${platform.x + 0.5} ${platform.y + 1} ${platform.z + 0.5}`);
    const lost = before.value - after.value;
    ctx.note(`fall health ${before.raw} -> ${after.raw} lost=${lost}`);
    if (!(lost > 0)) throw new Error(`10-block fall dealt no damage: ${before.raw} -> ${after.raw}`);
    return lost;
  }

  async function blockData(pos) {
    const value = (reply) => {
      const raw = String(reply ?? "");
      if (/Found no elements|No element|Found more than one/i.test(raw)) return null;
      const at = raw.indexOf("block data:");
      return at < 0 ? null : raw.slice(at + "block data:".length).trim();
    };
    const get = async (leaf) => value(await rcon(overworld(`data get block ${pos} ${leaf}`)));
    const parts = [];
    for (let slot = 0; slot <= 3; slot += 1) {
      const id = await get(`Items[{Slot:${slot}b}].id`);
      const custom = await get(`Items[{Slot:${slot}b}].components."minecraft:custom_data"`);
      const potion = await get(`Items[{Slot:${slot}b}].components."minecraft:potion_contents"`);
      if (id) parts.push(`slot ${slot} ${id} ${potion || ""} ${custom || ""}`);
    }
    return parts.join(" | ");
  }

  function fuguKind(text, kind) {
    const raw = String(text ?? "");
    return raw.includes(kind) && /fugupotions:kind|fugu_potions:kind|PublicBukkitValues|custom_data/.test(raw);
  }

  try {
    await ctx.step("plugins up", async () => {
      const line = await ctx.log.waitFor(/FuguPotions enabled/, 30_000);
      const cfg = readServerFile(path.join("plugins", "FuguPotions", "config.yml"));
      if (cfg) {
        const amplify = kindBlock(cfg, "amplify");
        const dealt = kindBlock(cfg, "dealt_up");
        const wide = kindBlock(cfg, "fov_wide");
        if (!/shop-price:\s*600\b/.test(amplify)) throw new Error(`amplify price is not 600: ${clip(amplify, 180)}`);
        if (!/shop-price:\s*500\b/.test(dealt)) throw new Error(`dealt_up price is not 500: ${clip(dealt, 180)}`);
        if (!/brew-ingredient:\s*glass_pane\b/.test(wide)) {
          throw new Error(`fov_wide ingredient is not glass_pane: ${clip(wide, 180)}`);
        }
        const fall = tuningValue(cfg, "high-gravity-fall-multiplier");
        if (fall != null && Number(fall) !== 1.8) {
          throw new Error(`high-gravity-fall-multiplier is ${fall}, expected 1.8`);
        }
      } else {
        ctx.note("server config was not read; shop GUI and brew still check the live values");
      }
      return line.match(/FuguPotions enabled/)[0];
    }, 40_000);

    await ctx.step("join", async () => {
      difficulty = await rcon("difficulty");
      bots[BOT] = await ctx.bots.join(BOT, 90_000);
      bots[BOT].physicsEnabled = false;
      await rcon(`gamemode survival ${BOT}`);
      await rcon(`effect clear ${BOT}`);
      await rcon(`fugupotion clear ${BOT}`);
      await rcon(`clear ${BOT}`);
      for (const slot of ["armor.head", "armor.chest", "armor.legs", "armor.feet", "weapon.offhand"]) {
        await rcon(`item replace entity ${BOT} ${slot} with minecraft:air`);
      }
      return `${BOT} survival`;
    }, 120_000);

    await ctx.step("shop prices", async () => {
      const bot = bots[BOT];
      const home = await openShop(bot);
      await ctx.sleep(700);
      const window = bot.currentWindow || home;
      let slot = findLabel(window, "ポーション");
      if (slot < 0) throw new Error(`shop home has no ポーション [${slotDump(window, 0, 45)}]`);
      await click(bot, slot);
      const deadline = Date.now() + 8_000;
      let list = window;
      while (Date.now() < deadline) {
        list = bot.currentWindow || window;
        if (findLabel(list, "効果2倍") >= 0) break;
        await ctx.sleep(200);
      }
      const amplifySlot = findLabel(list, "効果2倍");
      const dealtSlot = findLabel(list, "与ダメ増");
      if (amplifySlot < 0 || dealtSlot < 0) {
        throw new Error(`potion page missing prices [${slotDump(list, 0, 45)}]`);
      }
      const amplifyBlob = itemBlob(list.slots[amplifySlot]);
      const dealtBlob = itemBlob(list.slots[dealtSlot]);
      if (!amplifyBlob.includes("600.00")) throw new Error(`効果2倍 is not 600.00: ${clip(amplifyBlob, 300)}`);
      if (!dealtBlob.includes("500.00")) throw new Error(`与ダメ増 is not 500.00: ${clip(dealtBlob, 300)}`);
      closeWindow(bot);
      return "shop 効果2倍 600.00 / 与ダメ増 500.00";
    }, 40_000);

    await ctx.step("amplify twice", async () => {
      const bot = bots[BOT];
      await rcon(`effect clear ${BOT}`);
      await rcon(`fugupotion clear ${BOT}`);
      await rcon(`clear ${BOT}`);
      await rcon(`effect give ${BOT} minecraft:speed 120 0 true`);
      await ctx.sleep(300);
      const before = speedAmplifier(await rcon(`data get entity ${BOT} active_effects`));
      if (before !== 0) throw new Error(`speed did not start at 0: ${before}`);
      await rcon(`fugupotion give ${BOT} amplify 2`);
      const item = await waitPotion(bot);
      const firstHeard = ctx.bots.waitMessage(bot, (text) => strip(text).includes("1段強まった"), 12_000);
      await bot.equip(item, "hand");
      await bot.consume();
      const first = strip(await firstHeard);
      if (first.includes("さらに1段")) throw new Error(first);
      await ctx.sleep(300);
      const mid = speedAmplifier(await rcon(`data get entity ${BOT} active_effects`));
      if (mid !== 1) throw new Error(`first drink did not raise speed to 1: ${mid}`);
      const secondItem = await waitPotion(bot);
      const secondHeard = ctx.bots.waitMessage(bot, (text) => strip(text).includes("時間が延びた"), 12_000);
      await bot.equip(secondItem, "hand");
      await bot.consume();
      const second = strip(await secondHeard);
      if (second.includes("さらに1段") || second.includes("1段強まった")) throw new Error(second);
      await ctx.sleep(300);
      const after = speedAmplifier(await rcon(`data get entity ${BOT} active_effects`));
      if (after !== 1) throw new Error(`second drink changed speed ${mid} -> ${after}`);
      return `speed ${before}->${mid}->${after}; ${clip(second, 80)}`;
    }, 40_000);

    await ctx.step("high gravity fall", async () => {
      const bot = bots[BOT];
      const diff = String(difficulty).match(/\b(peaceful|easy|normal|hard)\b/i);
      if (diff && diff[1].toLowerCase() === "peaceful") {
        await rcon("difficulty easy");
        difficultyChanged = true;
      }
      await rcon(`effect clear ${BOT}`);
      await rcon(`fugupotion clear ${BOT}`);
      await placePlatform(bot);
      const plain = await fallOnce(bot);
      await rcon(`fugupotion clear ${BOT}`);
      await rcon(`fugupotion give ${BOT} high_gravity 1`);
      const potion = await waitPotion(bot);
      const heard = ctx.bots.waitMessage(bot, (text) => strip(text).includes("高重力になった"), 12_000);
      await bot.equip(potion, "hand");
      await bot.consume();
      await heard;
      const boosted = await fallOnce(bot);
      if (!(boosted > plain)) {
        throw new Error(`high gravity fall ${boosted} was not above vanilla ${plain}`);
      }
      return `10 blocks vanilla ${plain} -> high gravity ${boosted}`;
    }, 70_000);

    await ctx.step("brew glass pane", async () => {
      const spots = [
        [26100, 200, 26100],
        [26200, 180, 26200],
        [26300, 160, 26300],
      ];
      let site = null;
      for (const [x, y, z] of spots) {
        const floor = await rcon(overworld(`execute if block ${x} ${y} ${z} minecraft:air`));
        const stand = await rcon(overworld(`execute if block ${x + 1} ${y + 1} ${z} minecraft:air`));
        if (/passed/i.test(floor) && /passed/i.test(stand)) {
          site = { x, y, z };
          break;
        }
      }
      if (!site) throw new Error("no clear spot for the brewing stand");
      await rcon(overworld(`forceload add ${site.x} ${site.z}`));
      loads.push(site);
      const floorReply = await rcon(overworld(`setblock ${site.x} ${site.y} ${site.z} minecraft:barrier`));
      if (!/changed the block/i.test(floorReply)) throw new Error(clip(floorReply, 160));
      placed.push({ x: site.x, y: site.y, z: site.z });
      const stand = { x: site.x + 1, y: site.y + 1, z: site.z };
      const standReply = await rcon(overworld(`setblock ${stand.x} ${stand.y} ${stand.z} minecraft:brewing_stand`));
      if (!/changed the block/i.test(standReply)) throw new Error(clip(standReply, 160));
      placed.push(stand);
      const pos = `${stand.x} ${stand.y} ${stand.z}`;
      await rcon(overworld(`tp ${BOT} ${site.x + 0.5} ${site.y + 1} ${site.z + 0.5}`));
      await ctx.sleep(500);
      await rcon(overworld(`item replace block ${pos} container.4 with minecraft:blaze_powder 1`));
      await rcon(overworld(`item replace block ${pos} container.3 with minecraft:glass_pane 1`));
      const bottleCmds = [
        `item replace block ${pos} container.0 with minecraft:potion[potion_contents={potion:"minecraft:awkward"}] 1`,
        `item replace block ${pos} container.0 with minecraft:potion[minecraft:potion_contents={potion:"minecraft:awkward"}] 1`,
      ];
      for (const command of bottleCmds) {
        const bottle = await rcon(overworld(command));
        ctx.note(`awkward: ${clip(bottle, 160)}`);
        const stocked = await blockData(pos);
        if (/awkward/i.test(stocked) && /glass_pane/.test(stocked)) break;
      }
      const started = Date.now();
      let data = "";
      while (Date.now() - started < BREW_TIMEOUT_MS) {
        data = await blockData(pos);
        if (fuguKind(data, "fov_wide")) break;
        await ctx.sleep(2_000);
      }
      if (!fuguKind(data, "fov_wide")) {
        throw new Error(`glass pane did not brew fov_wide: ${clip(data, 300)}`);
      }
      return "fov_wide from glass_pane";
    }, 70_000);
  } finally {
    try {
      await rcon(`fugupotion clear ${BOT}`);
      await rcon(`effect clear ${BOT}`);
      await rcon(`clear ${BOT}`);
    } catch (err) {
      ctx.note(`clear: ${err.message}`);
    }
    for (const block of placed.reverse()) {
      try {
        await rcon(overworld(`setblock ${block.x} ${block.y} ${block.z} minecraft:air`));
      } catch (err) {
        ctx.note(`setblock air: ${err.message}`);
      }
    }
    for (const load of loads) {
      try {
        await rcon(overworld(`forceload remove ${load.x} ${load.z}`));
      } catch (err) {
        ctx.note(`forceload: ${err.message}`);
      }
    }
    try {
      await removePlatform();
    } catch (err) {
      ctx.note(`platform: ${err.message}`);
    }
    if (difficultyChanged && difficulty) {
      const name = String(difficulty).match(/\b(peaceful|easy|normal|hard)\b/i);
      if (name) await rcon(`difficulty ${name[1].toLowerCase()}`);
    }
    if (bots[BOT]) bots[BOT].physicsEnabled = false;
  }
}

async function waitPotion(bot) {
  const started = Date.now();
  while (Date.now() - started < 8_000) {
    const item = bot.inventory.items().find((it) => it && it.name === "potion");
    if (item) return item;
    await new Promise((resolve) => setTimeout(resolve, 100));
  }
  throw new Error(`no potion for ${bot.username}`);
}
