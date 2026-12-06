import crypto from "node:crypto";

// B-169 Pet Reborn end-to-end live verification.
// fugubot1 is the pet owner; fugubot2 is the non-owner and camera.
// Zero OP on bots: console RCON issues all admin/setup commands.
//
// Covers:
// 1. Plugin startup (FuguPlayerUx + FuguCombat)
// 2. Clean platform at (25500, 220, 25500), owned wolf, non-owner sneak-click refusal
// 3. 27-slot PetGearGui (inventoryStart=27), B-160 defense=10 affix + armor DR, mace outgoing bonus
// 4. Allay (amethyst_shard) & Axolotl (tropical_fish) contract taming + 54-slot /pet classic PetHubGui
// 5. Carry & Backpack toggles + Shift+F dismount
// 6. Bond XP combat growth (Lv.1 -> Lv.2) & friendly-fire melee block
// 7. Death -> Soul Sanctuary (0 drops) -> Soul tab -> Shard revive (gear+Lv intact) -> Free Reclaim
// 8. Full cleanup

export const budgetMs = 10 * 60 * 1000;

const TAG = "fugu_b169";
const WOLF_NAME = "B169オオカミ";
const ALLAY_NAME = "B169アレイ";
const AXOLOTL_NAME = "B169ウーパー";
const WOLF = `@e[type=minecraft:wolf,tag=${TAG},limit=1]`;
const ALLAY = `@e[type=minecraft:allay,tag=${TAG},limit=1]`;
const AXOLOTL = `@e[type=minecraft:axolotl,tag=${TAG},limit=1]`;
const ZOMBIE = `@e[type=minecraft:zombie,tag=${TAG},limit=1]`;

const KEY_HEAD = "fuguplayerux:pet_gear_head";
const KEY_CHEST = "fuguplayerux:pet_gear_chest";
const KEY_WEAPON = "fuguplayerux:pet_gear_weapon";
const KEY_OWNER = "fuguplayerux:pet_owner";
const KEY_BACKPACK = "fuguplayerux:pet_backpack";

// PetGearMenu (27-slot)
const GEAR_HEAD = 10;
const GEAR_CHEST = 11;
const GEAR_LEGS = 12;
const GEAR_WEAPON = 13;
const GEAR_SUMMARY = 15;
const GEAR_PET_INFO = 4;
const GEAR_CARRY = 22;
const GEAR_BACKPACK = 23;

// PetHubGui (54-slot)
const HUB_TAB_SOUL = 1;
const HUB_CARDS_START = 9;
const HUB_CARDS_END = 44;

const MACE_BONUS = 6;
const AFFIX_DEFENSE_PCT = 10;
const HURT_GAP_MS = 1300;
const COMMAND_GAP_MS = 11_000;

function strip(text) {
  return String(text ?? "").replace(/§./g, "");
}

function round3(value) {
  return Math.round(value * 1000) / 1000;
}

function vanillaLeft(damage, armor, toughness) {
  const denom = 2 + toughness / 4;
  const points = Math.min(20, Math.max(armor / 5, armor - damage / denom));
  return round3(damage * (1 - points / 25));
}

function lastNumber(text) {
  const nums = String(text).match(/-?\d+(?:\.\d+)?/g);
  if (!nums) return null;
  return Number(nums[nums.length - 1]);
}

function assertNear(actual, expected, tolerance, label, raw) {
  if (actual == null || Number.isNaN(actual)) {
    throw new Error(`${label} not numeric: ${raw}`);
  }
  if (Math.abs(actual - expected) > tolerance) {
    throw new Error(`${label} ${actual} expected ${expected} ± ${tolerance} raw=${raw}`);
  }
}

function passed(text) {
  return /passed|成功/i.test(String(text)) && !/failed|失敗/i.test(String(text));
}

function missingNbt(text) {
  return /found nothing|No entity was found|does not have|doesn't have|doesn.t have|Unable to find|No such element|no elements matching/i.test(
    String(text)
  );
}

function difficultyName(text) {
  const match = String(text).match(/\b(peaceful|easy|normal|hard)\b/i);
  return match ? match[1].toLowerCase() : null;
}

function fmt(pos) {
  return `${Number(pos.x).toFixed(2)} ${Number(pos.y).toFixed(2)} ${Number(pos.z).toFixed(2)}`;
}

function countItem(bot, name) {
  return bot.inventory
    .items()
    .filter((item) => item && item.name === name)
    .reduce((sum, item) => sum + item.count, 0);
}

function itemBlob(item) {
  if (!item) return "";
  try {
    return strip(JSON.stringify(item));
  } catch {
    return String(item.name || "");
  }
}

function normalizeUuid(value) {
  const hex = String(value || "")
    .replace(/-/g, "")
    .toLowerCase();
  if (!/^[0-9a-f]{32}$/.test(hex)) return "";
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

function offlineUuid(name) {
  const hash = crypto.createHash("md5").update(`OfflinePlayer:${name}`, "utf8").digest();
  hash[6] = (hash[6] & 0x0f) | 0x30;
  hash[8] = (hash[8] & 0x3f) | 0x80;
  return normalizeUuid(hash.toString("hex"));
}

function playerUuid(bot) {
  return normalizeUuid(bot.uuid) || offlineUuid(bot.username);
}

function uuidToInts(uuid) {
  const hex = String(uuid).replace(/-/g, "").toLowerCase();
  if (!/^[0-9a-f]{32}$/.test(hex)) throw new Error(`bad uuid ${uuid}`);
  const parts = [];
  for (let i = 0; i < 4; i += 1) {
    const n = Number.parseInt(hex.slice(i * 8, i * 8 + 8), 16);
    parts.push(n >= 0x80000000 ? n - 0x100000000 : n);
  }
  return parts;
}

function intsToUuid(raw) {
  const match = String(raw).match(/\[I;\s*(-?\d+)\s*,\s*(-?\d+)\s*,\s*(-?\d+)\s*,\s*(-?\d+)\s*\]/);
  if (!match) return "";
  const hex = match
    .slice(1, 5)
    .map((part) => {
      let n = Number(part);
      if (n < 0) n += 0x100000000;
      return n.toString(16).padStart(8, "0");
    })
    .join("");
  return normalizeUuid(hex);
}

function intsIn(raw, ints) {
  return String(raw).replace(/\s+/g, "").includes(`[I;${ints.join(",")}]`);
}

function windowTitle(window) {
  if (!window || window.title == null) return "";
  const title = window.title;
  if (typeof title === "string") return strip(title);
  const parts = [];
  try {
    if (typeof title.toString === "function") {
      const text = title.toString();
      if (text && text !== "[object Object]") parts.push(strip(text));
    }
  } catch {
    // keep JSON fallback
  }
  try {
    parts.push(strip(JSON.stringify(title.json ?? title)));
  } catch {
    parts.push(strip(String(title)));
  }
  return parts.join(" ");
}

function slotOf(window, name, from = 0) {
  const slots = (window && window.slots) || [];
  for (let i = from; i < slots.length; i += 1) {
    const item = slots[i];
    if (item && item.name === name) return i;
  }
  return -1;
}

function slotDump(window, from, to) {
  const slots = (window && window.slots) || [];
  const end = Math.min(to, slots.length);
  const names = [];
  for (let i = from; i < end; i += 1) {
    if (slots[i]) names.push(`${i}:${slots[i].name}x${slots[i].count}`);
  }
  return names.join(",") || "(empty)";
}

function liveWindow(bot, window) {
  return bot.currentWindow || window;
}

function nearest(bot, kind) {
  if (!bot || !bot.entity) return null;
  let best = null;
  let bestD = Infinity;
  for (const entity of Object.values(bot.entities)) {
    if (!entity || entity === bot.entity || !entity.position) continue;
    if (String(entity.name || "").toLowerCase() !== kind) continue;
    const dist = entity.position.distanceTo(bot.entity.position);
    if (dist < bestD) {
      best = entity;
      bestD = dist;
    }
  }
  return best;
}

function parsePos(raw) {
  const match = String(raw).match(/\[([^\]]+)\]/);
  if (!match) return null;
  const nums = match[1].match(/-?\d+(?:\.\d+)?/g);
  if (!nums || nums.length < 3) return null;
  return { x: Number(nums[0]), y: Number(nums[1]), z: Number(nums[2]) };
}

export async function run(ctx) {
  const bots = {};
  const lastCmdAt = new Map();
  const hurtAt = new Map();
  const state = {
    platform: null,
    difficulty: null,
    difficultyChanged: false,
    ownerUuid: "",
    ownerInts: [],
    wolfAt: null,
    allayAt: null,
    axolotlAt: null,
    camera: null,
    wolfUuid: "",
    allayUuid: "",
    axolotlUuid: "",
    revivedWolfUuid: "",
  };

  async function rcon(commandText) {
    return strip(await ctx.rcon.command(commandText));
  }

  async function pauseCmd(bot) {
    const nextAt = (lastCmdAt.get(bot.username) || 0) + COMMAND_GAP_MS;
    const wait = nextAt - Date.now();
    if (wait > 0) await ctx.sleep(wait);
    lastCmdAt.set(bot.username, Date.now());
  }

  async function tp(bot, pos) {
    await rcon(`tp ${bot.username} ${fmt(pos)}`);
    await ctx.sleep(450);
  }

  async function clearBot(bot) {
    await rcon(`clear ${bot.username}`);
    const deadline = Date.now() + 8_000;
    let last = "";
    while (Date.now() < deadline) {
      const items = bot.inventory.items();
      last = items.map((item) => `${item.name}x${item.count}`).join(",") || "(empty)";
      if (items.length === 0) {
        await ctx.sleep(200);
        if (bot.inventory.items().length === 0) return;
      }
      await ctx.sleep(150);
    }
    throw new Error(`${bot.username} inventory not clear (${last})`);
  }

  async function give(bot, itemExpr, expectedName, count = 1) {
    const before = countItem(bot, expectedName);
    const reply = await rcon(`give ${bot.username} ${itemExpr} ${count}`);
    const deadline = Date.now() + 8_000;
    let have = before;
    while (Date.now() < deadline) {
      have = countItem(bot, expectedName);
      if (have >= before + count) return reply;
      await ctx.sleep(150);
    }
    throw new Error(`give ${itemExpr} stuck at ${have} (wanted ${before + count}): ${reply}`);
  }

  async function emptyHand(bot) {
    for (let hot = 0; hot <= 8; hot += 1) {
      if (!bot.inventory.slots[36 + hot]) {
        if (bot.quickBarSlot !== hot) bot.setQuickBarSlot(hot);
        await ctx.sleep(300);
        if (bot.heldItem) {
          throw new Error(`${bot.username} still holds ${bot.heldItem.name} on hotbar ${hot}`);
        }
        return hot;
      }
    }
    throw new Error(`${bot.username} has no empty hotbar slot`);
  }

  async function serverHand(name) {
    const raw = await rcon(`data get entity ${name} SelectedItem`);
    if (missingNbt(raw)) return "";
    return raw.slice(0, 180);
  }

  async function holdItem(bot, itemName) {
    let hot = -1;
    for (let i = 0; i <= 8; i += 1) {
      const slotItem = bot.inventory.slots[36 + i];
      if (slotItem && slotItem.name === itemName) {
        hot = i;
        break;
      }
    }
    if (hot < 0) {
      const invSlot = bot.inventory.items().find((i) => i && i.name === itemName);
      if (!invSlot) throw new Error(`${bot.username} does not have ${itemName}`);
      const emptyHot = await emptyHand(bot);
      const invIndex = invSlot.slot >= 9 && invSlot.slot <= 35 ? invSlot.slot - 9 : -1;
      if (invIndex < 0) throw new Error(`${itemName} unexpected slot ${invSlot.slot}`);
      await rcon(`item replace entity ${bot.username} hotbar.${emptyHot} from entity ${bot.username} inventory.${invIndex}`);
      await ctx.sleep(250);
      hot = emptyHot;
    }
    bot.setQuickBarSlot(hot);
    const deadline = Date.now() + 4_000;
    while (Date.now() < deadline) {
      const hand = await serverHand(bot.username);
      if (hand.includes(itemName)) return hot;
      bot.setQuickBarSlot(hot);
      await ctx.sleep(150);
    }
    throw new Error(`${bot.username} failed to hold ${itemName} in SelectedItem`);
  }

  // Protocol 26.1/26.2 maps hand to "main_hand"/"off_hand" and requires sneaking:true.
  async function sneakUse(bot, mob) {
    const aim = mob.position.offset(0, 0.5, 0);
    try {
      await bot.lookAt(aim, true);
    } catch (err) {
      ctx.note(`look ${mob.name || "mob"}: ${err.message}`);
    }
    bot._client.write("use_entity", {
      target: mob.id,
      hand: "main_hand",
      location: { x: 0, y: 0.5, z: 0 },
      sneaking: true,
    });
  }

  async function waitMob(bot, kind, timeoutMs = 8_000) {
    const started = Date.now();
    while (Date.now() - started < timeoutMs) {
      const mob = nearest(bot, kind);
      if (mob && mob.position.distanceTo(bot.entity.position) < 8) return mob;
      await ctx.sleep(150);
    }
    const names = Object.values(bot.entities)
      .filter((entity) => entity && entity.name && entity !== bot.entity)
      .map((entity) => entity.name)
      .slice(0, 12)
      .join(",");
    throw new Error(`no ${kind} within 8 blocks of ${bot.username} (${names || "no entities"})`);
  }

  function waitWindow(bot, titleSub = "", timeoutMs = 10_000) {
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        bot.removeListener("windowOpen", onOpen);
        reject(new Error(`window timeout${titleSub ? ` (${titleSub})` : ""}`));
      }, timeoutMs);
      function onOpen(window) {
        if (titleSub && !windowTitle(window).includes(titleSub)) return;
        clearTimeout(timer);
        bot.removeListener("windowOpen", onOpen);
        resolve(window);
      }
      bot.on("windowOpen", onOpen);
    });
  }

  async function closeWindow(bot) {
    const window = bot.currentWindow;
    if (!window) return;
    try {
      bot.closeWindow(window);
    } catch (err) {
      ctx.note(`close window: ${err.message}`);
    }
    const deadline = Date.now() + 3_000;
    while (bot.currentWindow && Date.now() < deadline) await ctx.sleep(100);
    await ctx.sleep(250);
  }

  async function openByChat(bot, chatText, titleSub) {
    await closeWindow(bot);
    await pauseCmd(bot);
    const pending = waitWindow(bot, titleSub, 15_000);
    pending.catch(() => {});
    bot.chat(chatText);
    const win = await pending;
    await ctx.sleep(250);
    return win;
  }

  async function chatCommand(bot, chatText, predicate, timeoutMs = 15_000) {
    await pauseCmd(bot);
    const heard = ctx.bots.waitMessage(bot, (line) => predicate(strip(line)), timeoutMs);
    heard.catch(() => {});
    bot.chat(chatText);
    return strip(await heard);
  }

  async function click(bot, slot, button, mode) {
    try {
      await bot.clickWindow(slot, button, mode);
      return "ok";
    } catch (err) {
      const message = err && err.message ? err.message : String(err);
      ctx.note(`click ${slot} button=${button} mode=${mode}: ${message}`);
      return message;
    }
  }

  async function waitSlotName(bot, window, slot, name, timeoutMs = 5_000) {
    const started = Date.now();
    let seen = "";
    while (Date.now() - started < timeoutMs) {
      const current = liveWindow(bot, window);
      const item = current && current.slots ? current.slots[slot] : null;
      seen = item ? item.name : "(empty)";
      if (seen === name) return item;
      await ctx.sleep(150);
    }
    const current = liveWindow(bot, window);
    throw new Error(`slot ${slot} is ${seen}, expected ${name}; top=${slotDump(current, 0, 27)}`);
  }

  async function cursorPlace(bot, window, from, dest, name) {
    await click(bot, from, 0, 0);
    await ctx.sleep(200);
    await click(bot, dest, 0, 0);
    await ctx.sleep(300);
    await waitSlotName(bot, window, dest, name);
  }

  async function shiftOut(bot, window, slot, name) {
    const before = countItem(bot, name);
    await click(bot, slot, 0, 1);
    const started = Date.now();
    while (Date.now() - started < 5_000) {
      if (countItem(bot, name) > before) return countItem(bot, name);
      await ctx.sleep(150);
    }
    const current = liveWindow(bot, window);
    throw new Error(
      `shift-out ${name} from ${slot} inv=${countItem(bot, name)} top=${slotDump(current, 0, 27)}`
    );
  }

  function assertGearTitle(title) {
    const text = String(title || "");
    if (!text.includes("ペット装備") || !text.includes("オオカミ")) {
      throw new Error(`gear title: ${text}`);
    }
    return text;
  }

  async function openGear(bot) {
    await closeWindow(bot);
    await emptyHand(bot);
    const hand = await serverHand(bot.username);
    if (hand) throw new Error(`${bot.username} SelectedItem before open: ${hand}`);
    const mob = await waitMob(bot, "wolf");
    bot.setControlState("sneak", true);
    await ctx.sleep(350);
    const pending = waitWindow(bot, "ペット装備", 8_000);
    const refused = ctx.bots.waitMessage(
      bot,
      (line) =>
        line.includes("それはあなたのペットではありません")
        || line.includes("馬系はペット装備")
        || line.includes("権限がありません"),
      8_500
    );
    pending.catch(() => {});
    refused.catch(() => {});
    try {
      let winner = null;
      for (let attempt = 1; attempt <= 3 && !winner; attempt += 1) {
        await sneakUse(bot, mob);
        winner = await Promise.race([
          pending.then((window) => ({ window })).catch(() => null),
          refused.then((line) => ({ line })).catch(() => null),
          ctx.sleep(1500).then(() => null),
        ]);
        if (!winner) ctx.note(`open attempt ${attempt} got no window`);
      }
      if (!winner) {
        winner = await Promise.race([
          pending.then((window) => ({ window })).catch(() => null),
          refused.then((line) => ({ line })).catch(() => null),
        ]);
      }
      if (!winner || winner.line) {
        throw new Error(`open refused: ${winner ? winner.line : "no window"}`);
      }
      await ctx.sleep(300);
      const title = assertGearTitle(windowTitle(winner.window));
      const start = winner.window.inventoryStart;
      if (start !== 27) {
        throw new Error(`inventoryStart ${start}, expected 27 for B-169 27-slot GUI`);
      }
      return { window: winner.window, title, mob };
    } finally {
      bot.setControlState("sneak", false);
    }
  }

  async function refusalClick(bot, kind, needle) {
    await clearBot(bot);
    await emptyHand(bot);
    const mob = await waitMob(bot, kind);
    bot.setControlState("sneak", true);
    await ctx.sleep(350);
    const heard = ctx.bots.waitMessage(bot, (line) => line.includes(needle), 8_000);
    heard.catch(() => {});
    let opened = null;
    const onOpen = (window) => {
      opened = window;
    };
    bot.on("windowOpen", onOpen);
    const linePromise = heard.then((line) => ({ line: strip(line) })).catch(() => null);
    try {
      for (let attempt = 1; attempt <= 3; attempt += 1) {
        await sneakUse(bot, mob);
        const winner = await Promise.race([
          linePromise,
          ctx.sleep(1200).then(() => null),
        ]);
        const window = opened || bot.currentWindow;
        if (winner && winner.line) {
          await ctx.sleep(400);
          return { line: winner.line, window, title: windowTitle(window) };
        }
        if (window) {
          return { line: winner && winner.line ? winner.line : "", window, title: windowTitle(window) };
        }
      }
      const line = strip(await heard);
      await ctx.sleep(400);
      const window = opened || bot.currentWindow;
      return { line, window, title: windowTitle(window) };
    } finally {
      bot.removeListener("windowOpen", onOpen);
      bot.setControlState("sneak", false);
    }
  }

  async function pdcHas(selector, key) {
    const raw = await rcon(`data get entity ${selector} BukkitValues."${key}"`);
    if (!missingNbt(raw) && (/\[B;/.test(raw) || /following entity data/i.test(raw))) {
      return { ok: true, raw: raw.slice(0, 160) };
    }
    if (missingNbt(raw)) return { ok: false, raw: raw.slice(0, 160) };
    const all = await rcon(`data get entity ${selector} BukkitValues`);
    if (missingNbt(all)) return { ok: false, raw: all.slice(0, 160) };
    return { ok: all.includes(key), raw: all.slice(0, 160) };
  }

  async function requireKeys(selector, expected) {
    const found = {};
    for (const [name, key] of Object.entries(expected)) {
      found[name] = await pdcHas(selector, key);
      ctx.note(`${name} ${key} ok=${found[name].ok} ${found[name].raw}`);
    }
    return found;
  }

  async function readHealth(selector) {
    const raw = await rcon(`data get entity ${selector} Health`);
    if (missingNbt(raw)) throw new Error(`health read failed: ${raw}`);
    const value = lastNumber(raw);
    if (value == null || Number.isNaN(value)) throw new Error(`health not numeric: ${raw}`);
    return { raw, value };
  }

  async function tryAttribute(selector, pairs) {
    const lines = [];
    for (const [name, value] of pairs) {
      const reply = await rcon(`attribute ${selector} ${name} base set ${value}`);
      lines.push(`${name}: ${reply.slice(0, 90)}`);
      if (!/unknown|no such|not found|does not|cannot|invalid|expected/i.test(reply)) break;
    }
    return lines.join(" | ");
  }

  async function prepareWolf() {
    await rcon(`effect clear ${WOLF}`);
    await rcon(`effect give ${WOLF} minecraft:instant_health 1 10 true`);
    await ctx.sleep(400);
    await rcon(`effect clear ${WOLF} minecraft:instant_health`);
    await ctx.sleep(200);
  }

  async function prepareZombie() {
    await rcon(`effect clear ${ZOMBIE}`);
    await rcon(`effect give ${ZOMBIE} minecraft:fire_resistance 300 0 true`);
    await rcon(`data merge entity ${ZOMBIE} {Health:80f,Fire:0s}`);
    await ctx.sleep(200);
  }

  async function measureLoss(selector, amount, by, prepare) {
    const waitMs = (hurtAt.get(selector) || 0) + HURT_GAP_MS - Date.now();
    if (waitMs > 0) await ctx.sleep(waitMs);
    if (prepare) await prepare();
    const h0 = await readHealth(selector);
    if (h0.value < amount + 2) {
      throw new Error(`health ${h0.value} too low for a ${amount} hit (${h0.raw})`);
    }
    const commandText = by
      ? `damage ${selector} ${amount} minecraft:mob_attack by ${by}`
      : `damage ${selector} ${amount} minecraft:mob_attack`;
    const reply = await rcon(commandText);
    hurtAt.set(selector, Date.now());
    const samples = [];
    let h1 = h0;
    for (let i = 0; i < 5; i += 1) {
      await ctx.sleep(100);
      h1 = await readHealth(selector);
      samples.push(h1.value);
    }
    if (h0.value - h1.value <= 0) {
      await ctx.sleep(300);
      h1 = await readHealth(selector);
      samples.push(h1.value);
    }
    const immediate = samples.find((value) => h0.value - value > 0.05);
    const measured = immediate == null ? h1.value : immediate;
    const loss = round3(h0.value - measured);
    ctx.note(
      `hit amount=${amount}${by ? ` by=${by}` : ""} loss=${loss} samples=${samples.join(",")} reply=${reply.slice(0, 100)}`
    );
    if (measured <= 0) throw new Error(`entity died from ${amount}: ${reply} ${h0.raw} -> ${measured}`);
    return { h0, h1, loss, reply };
  }

  async function groundNames(pos) {
    const commandText = (fieldPath) =>
      `execute positioned ${fmt(pos)} as @e[type=minecraft:item,distance=..10] run data get entity @s ${fieldPath}`;
    const raw = await rcon(commandText("Item.id"));
    if (/iron_|mace/.test(raw) || !/Can't get|found nothing|Unknown/i.test(raw)) return raw;
    const alt = await rcon(commandText("item.id"));
    return `${raw} || ${alt}`;
  }

  async function placePlatform(bot) {
    const spots = [
      [25500, 220, 25500],
      [25500, 180, 25500],
      [25500, 140, 25500],
      [25600, 220, 25600],
    ];
    for (const [x, y, z] of spots) {
      await rcon(`tp ${bot.username} ${x} ${y} ${z}`);
      await ctx.sleep(400);
      const below = await rcon(`execute at ${bot.username} if block ~ ~-1 ~ minecraft:air`);
      const feet = await rcon(`execute at ${bot.username} if block ~ ~ ~ minecraft:air`);
      const head = await rcon(`execute at ${bot.username} if block ~ ~1 ~ minecraft:air`);
      const above = await rcon(`execute at ${bot.username} if block ~ ~2 ~ minecraft:air`);
      if ([below, feet, head, above].every((line) => passed(line))) {
        state.platform = {
          x1: x - 5,
          y: y - 1,
          z1: z - 5,
          x2: x + 5,
          z2: z + 5,
          standX: x + 0.5,
          standY: y,
          standZ: z + 0.5,
        };
        await rcon(
          `fill ${state.platform.x1} ${state.platform.y} ${state.platform.z1} ${state.platform.x2} ${state.platform.y} ${state.platform.z2} minecraft:stone`
        );
        const stand = { x: state.platform.standX, y: state.platform.standY, z: state.platform.standZ };
        await tp(bot, stand);
        return fmt(stand);
      }
    }
    throw new Error("no clear spot for the B-169 pet platform");
  }

  async function removePlatform() {
    const platform = state.platform;
    if (!platform) return;
    await rcon(
      `fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:air`
    );
    state.platform = null;
  }

  async function summonOwnedWolf(pos) {
    const ints = state.ownerInts.join(",");
    const reply = await rcon(
      `summon minecraft:wolf ${fmt(pos)} {Tags:["${TAG}","boss"],PersistenceRequired:1b,Tame:1b,Owner:[I;${ints}],NoAI:1b,Sitting:1b,CustomName:{text:"${WOLF_NAME}"},CustomNameVisible:0b}`
    );
    if (/error|unknown|incorrect|failed|失敗/i.test(reply)) {
      throw new Error(`summon wolf: ${reply}`);
    }
    return reply;
  }

  async function summonWild(kind, pos, customName, extra = "") {
    const reply = await rcon(
      `summon minecraft:${kind} ${fmt(pos)} {Tags:["${TAG}","boss"],PersistenceRequired:1b,NoAI:1b,CustomName:{text:"${customName}"},CustomNameVisible:0b${extra}}`
    );
    if (/error|unknown|incorrect|failed|失敗/i.test(reply)) {
      throw new Error(`summon ${kind}: ${reply}`);
    }
    return reply;
  }

  async function summonZombieForWolf() {
    await rcon(`kill ${ZOMBIE}`);
    await ctx.sleep(200);
    if (state.difficulty === "peaceful") {
      await rcon("difficulty easy");
      state.difficultyChanged = true;
    }
    const zombieAt = {
      x: state.wolfAt.x + 20,
      y: state.wolfAt.y + 2,
      z: state.wolfAt.z,
    };
    const zx = Math.floor(zombieAt.x);
    const zy = Math.floor(zombieAt.y);
    const zz = Math.floor(zombieAt.z);
    await rcon(`fill ${zx - 1} ${zy} ${zz - 1} ${zx + 1} ${zy + 2} ${zz + 1} minecraft:air`);
    await rcon(`setblock ${zx} ${zy - 1} ${zz} minecraft:stone`);
    const summoned = await rcon(
      `summon minecraft:zombie ${fmt(zombieAt)} {Tags:["${TAG}","boss"],NoAI:1b,NoGravity:1b,PersistenceRequired:1b,CanPickUpLoot:0b,Health:20f,Fire:0s}`
    );
    if (/error|unknown|incorrect|failed|失敗/i.test(summoned)) {
      throw new Error(`summon zombie: ${summoned}`);
    }
    await tryAttribute(ZOMBIE, [
      ["minecraft:max_health", 80],
      ["minecraft:generic.max_health", 80],
    ]);
    await tryAttribute(ZOMBIE, [
      ["minecraft:armor", 0],
      ["minecraft:generic.armor", 0],
    ]);
    await rcon(`data merge entity ${ZOMBIE} {Health:80f,Fire:0s}`);
    for (const slot of ["armor.head", "armor.chest", "armor.legs", "armor.feet"]) {
      await rcon(`item replace entity ${ZOMBIE} ${slot} with minecraft:air`);
    }
    await rcon(`effect give ${ZOMBIE} minecraft:fire_resistance 300 0 true`);
    return zombieAt;
  }

  async function waitCarried(want) {
    const started = Date.now();
    let last = "";
    while (Date.now() - started < 5_000) {
      const id = await rcon("data get entity fugubot1 Passengers[0].id");
      const tags = await rcon("data get entity fugubot1 Passengers[0].Tags");
      last = `id=${id.slice(0, 100)} tags=${tags.slice(0, 100)}`;
      const riding = /minecraft:wolf/.test(id) || new RegExp(TAG).test(tags);
      if (riding === want) return last;
      await ctx.sleep(250);
    }
    throw new Error(`${want ? "wolf is not a passenger" : "wolf is still carried"}: ${last}`);
  }

  async function frame(bot, point, label, height) {
    try {
      if (point && point.position) {
        await bot.lookAt(point.position.offset(0, height, 0), true);
      } else if (point && point.offset) {
        await bot.lookAt(point.offset(0, height, 0), true);
      }
    } catch (err) {
      ctx.note(`look ${label}: ${err.message}`);
    }
    await ctx.sleep(300);
    await ctx.shot(bot, label);
  }

  // Release Soul Sanctuary entries (optionally filtered by substring, or all on cleanup)
  async function releaseSoulPets(bot, nameFilter = "") {
    if (!bot || !bot.entity) return 0;
    const win = await openByChat(bot, "/pet classic", "ペット管理ハブ");
    let released = 0;
    try {
      await click(bot, HUB_TAB_SOUL, 0, 0);
      await ctx.sleep(400);
      for (let guard = 0; guard < 16; guard += 1) {
        const current = liveWindow(bot, win);
        let targetSlot = -1;
        for (let s = HUB_CARDS_START; s <= HUB_CARDS_END; s += 1) {
          const item = current.slots[s];
          if (!item) continue;
          if (!nameFilter || itemBlob(item).includes(nameFilter)) {
            targetSlot = s;
            break;
          }
        }
        if (targetSlot < 0) break;
        const heard = ctx.bots.waitMessage(
          bot,
          (line) => line.includes("魂を手放しました"),
          5_000
        );
        heard.catch(() => {});
        await click(bot, targetSlot, 1, 1);
        await ctx.sleep(250);
        await click(bot, targetSlot, 1, 1);
        await heard.catch(() => {});
        await ctx.sleep(350);
        released += 1;
      }
    } finally {
      await closeWindow(bot);
    }
    return released;
  }

  try {
    // 1. plugin up
    await ctx.step(
      "plugin up",
      async () => {
        const uxLine = await ctx.log.waitFor(/FuguPlayerUx enabled/, 30_000);
        const combatLine = await ctx.log.waitFor(/FuguCombat/, 30_000);
        const pluginsReply = await rcon("plugins");
        if (!pluginsReply.includes("FuguPlayerUx") || !pluginsReply.includes("FuguCombat")) {
          throw new Error(`missing required plugins in reply: ${pluginsReply}`);
        }
        return `${uxLine.match(/FuguPlayerUx enabled[^\r\n]*/)?.[0] || "FuguPlayerUx"} | ${combatLine.match(/FuguCombat[^\r\n]*/)?.[0] || "FuguCombat"}`;
      },
      45_000
    );

    // 2. setup platform & owned wolf & non-owner refusal
    await ctx.step(
      "setup platform & owned wolf",
      async () => {
        await rcon(`kill @e[tag=${TAG}]`);
        state.difficulty = difficultyName(await rcon("difficulty"));
        for (const name of ["fugubot1", "fugubot2"]) {
          await rcon(`deop ${name}`);
          bots[name] = await ctx.bots.join(name, 90_000);
          bots[name].physicsEnabled = false;
          await rcon(`gamemode survival ${name}`);
          await rcon(`effect clear ${name}`);
          await rcon(`clear ${name}`);
          await rcon(`effect give ${name} minecraft:resistance 1000000 1 true`);
          await rcon(`effect give ${name} minecraft:slow_falling 1000000 0 true`);
        }
        // Ensure fugubot1 has an empty Soul tab before starting so /pet revive targets our wolf cleanly
        const preReleased = await releaseSoulPets(bots.fugubot1);
        if (preReleased > 0) {
          ctx.note(`released ${preReleased} stale Soul Sanctuary pet(s) before test`);
          await clearBot(bots.fugubot1);
        }

        const spot = await placePlatform(bots.fugubot1);
        state.ownerUuid = playerUuid(bots.fugubot1);
        state.ownerInts = uuidToInts(state.ownerUuid);
        state.wolfAt = {
          x: state.platform.standX + 1.3,
          y: state.platform.standY,
          z: state.platform.standZ,
        };
        state.allayAt = {
          x: state.platform.standX + 1.5,
          y: state.platform.standY + 0.3,
          z: state.platform.standZ - 1.5,
        };
        state.axolotlAt = {
          x: state.platform.standX + 1.5,
          y: state.platform.standY,
          z: state.platform.standZ + 1.5,
        };
        state.camera = {
          x: state.platform.standX + 3.2,
          y: state.platform.standY,
          z: state.platform.standZ + 3.2,
        };

        await summonOwnedWolf(state.wolfAt);
        await ctx.sleep(600);
        const ownerRaw = await rcon(`data get entity ${WOLF} Owner`);
        if (!intsIn(ownerRaw, state.ownerInts)) {
          throw new Error(`owner ${ownerRaw} expected [I;${state.ownerInts.join(",")}]`);
        }
        await tryAttribute(WOLF, [
          ["minecraft:max_health", 20],
          ["minecraft:generic.max_health", 20],
        ]);
        await rcon(`data merge entity ${WOLF} {Health:20f,Sitting:1b}`);
        await ctx.sleep(250);
        const health = await readHealth(WOLF);
        if (health.value < 18) {
          throw new Error(`wolf health ${health.value} < 18: ${health.raw}`);
        }
        state.wolfUuid = intsToUuid(await rcon(`data get entity ${WOLF} UUID`));
        if (!state.wolfUuid) throw new Error("missing wolf UUID");

        // Verify non-owner (fugubot2) sneak+right-click is refused
        await tp(bots.fugubot2, {
          x: state.wolfAt.x,
          y: state.wolfAt.y,
          z: state.wolfAt.z + 1.2,
        });
        const refused = await refusalClick(bots.fugubot2, "wolf", "それはあなたのペットではありません");
        if (refused.window) {
          try {
            bots.fugubot2.closeWindow(refused.window);
          } catch {
            // ignore
          }
          throw new Error(`non-owner opened window: ${refused.title}`);
        }
        if (!refused.line.includes("それはあなたのペットではありません")) {
          throw new Error(`non-owner refusal line: ${refused.line}`);
        }
        await tp(bots.fugubot2, state.camera);
        return `spot=${spot} wolf=${state.wolfUuid} nonOwner=refused`;
      },
      180_000
    );

    // 3. 27-slot gear GUI + mace + B-160 affix
    await ctx.step(
      "27-slot gear GUI + mace + B-160 affix",
      async () => {
        await clearBot(bots.fugubot1);
        await tp(bots.fugubot1, {
          x: state.platform.standX,
          y: state.platform.standY,
          z: state.platform.standZ,
        });
        await give(
          bots.fugubot1,
          'minecraft:iron_helmet[custom_data={PublicBukkitValues:{"fugucrafting:affix_body":"defense=10"}}]',
          "iron_helmet",
          1
        );
        await give(bots.fugubot1, "minecraft:iron_chestplate", "iron_chestplate", 1);
        await give(bots.fugubot1, "minecraft:mace", "mace", 1);

        const affixVerify = await rcon(
          'data get entity fugubot1 Inventory[{id:"minecraft:iron_helmet"}].components."minecraft:custom_data".PublicBukkitValues."fugucrafting:affix_body"'
        );
        if (!affixVerify.includes("defense=10")) {
          throw new Error(`iron_helmet missing defense=10 affix: ${affixVerify}`);
        }

        const opened = await openGear(bots.fugubot1);
        await waitSlotName(bots.fugubot1, opened.window, GEAR_HEAD, "gray_stained_glass_pane");
        await waitSlotName(bots.fugubot1, opened.window, GEAR_CHEST, "gray_stained_glass_pane");
        await waitSlotName(bots.fugubot1, opened.window, GEAR_WEAPON, "gray_stained_glass_pane");
        await waitSlotName(bots.fugubot1, opened.window, GEAR_SUMMARY, "paper");
        await waitSlotName(bots.fugubot1, opened.window, GEAR_CARRY, "lead");
        await waitSlotName(bots.fugubot1, opened.window, GEAR_BACKPACK, "bundle");

        let win = liveWindow(bots.fugubot1, opened.window);
        const helmetFrom = slotOf(win, "iron_helmet", 27);
        const chestFrom = slotOf(win, "iron_chestplate", 27);
        const maceFrom = slotOf(win, "mace", 27);
        if (helmetFrom < 27 || chestFrom < 27 || maceFrom < 27) {
          throw new Error(`gear not in player slots >=27: ${slotDump(win, 27, 63)}`);
        }

        await cursorPlace(bots.fugubot1, win, helmetFrom, GEAR_HEAD, "iron_helmet");
        win = liveWindow(bots.fugubot1, win);
        await cursorPlace(bots.fugubot1, win, slotOf(win, "iron_chestplate", 27), GEAR_CHEST, "iron_chestplate");
        win = liveWindow(bots.fugubot1, win);
        await cursorPlace(bots.fugubot1, win, slotOf(win, "mace", 27), GEAR_WEAPON, "mace");

        const summaryItem = await waitSlotName(bots.fugubot1, win, GEAR_SUMMARY, "paper");
        const summaryText = itemBlob(summaryItem);
        if (!summaryText.includes("防御+10%")) {
          throw new Error(`SUMMARY missing B-160 defense+10%: ${summaryText.slice(0, 300)}`);
        }

        const wolfSeen = nearest(bots.fugubot1, "wolf");
        await frame(bots.fugubot1, wolfSeen, "27slot-gear-gui", 0.6);
        await closeWindow(bots.fugubot1);
        await ctx.sleep(400);

        const savedKeys = await requireKeys(state.wolfUuid, {
          head: KEY_HEAD,
          chest: KEY_CHEST,
          weapon: KEY_WEAPON,
        });
        if (!savedKeys.head.ok || !savedKeys.chest.ok || !savedKeys.weapon.ok) {
          throw new Error(
            `missing saved PDC head=${savedKeys.head.ok} chest=${savedKeys.chest.ok} weapon=${savedKeys.weapon.ok}`
          );
        }

        // Verify armor + B-160 defense=10 damage reduction
        await summonZombieForWolf();
        const unarmoredOpen = await openGear(bots.fugubot1);
        await shiftOut(bots.fugubot1, unarmoredOpen.window, GEAR_HEAD, "iron_helmet");
        await shiftOut(bots.fugubot1, unarmoredOpen.window, GEAR_CHEST, "iron_chestplate");
        await closeWindow(bots.fugubot1);
        await ctx.sleep(300);

        const plainIn = await measureLoss(WOLF, 10, ZOMBIE, prepareWolf);
        if (!(plainIn.loss >= 1)) {
          throw new Error(`unarmored hit did nothing: ${plainIn.loss}`);
        }

        const rearmOpen = await openGear(bots.fugubot1);
        let rearmWin = liveWindow(bots.fugubot1, rearmOpen.window);
        await cursorPlace(bots.fugubot1, rearmWin, slotOf(rearmWin, "iron_helmet", 27), GEAR_HEAD, "iron_helmet");
        rearmWin = liveWindow(bots.fugubot1, rearmWin);
        await cursorPlace(bots.fugubot1, rearmWin, slotOf(rearmWin, "iron_chestplate", 27), GEAR_CHEST, "iron_chestplate");
        await closeWindow(bots.fugubot1);
        await ctx.sleep(300);

        const armoredIn = await measureLoss(WOLF, 10, ZOMBIE, prepareWolf);
        const vanillaOnly = vanillaLeft(plainIn.loss, 8, 0);
        const expectedIn = round3(vanillaOnly * (1 - AFFIX_DEFENSE_PCT / 100));
        assertNear(
          armoredIn.loss,
          expectedIn,
          Math.max(0.15, plainIn.loss * 0.03),
          "armor + defense=10 affix incoming",
          `plain=${plainIn.loss} vanillaOnly=${vanillaOnly} armored=${armoredIn.loss}`
        );
        if (!(armoredIn.loss < vanillaOnly - 0.1)) {
          throw new Error(`B-160 defense=10 did not reduce below vanilla armor (${armoredIn.loss} vs ${vanillaOnly})`);
        }

        // Verify mace adds +6 outgoing damage
        const noWeaponOpen = await openGear(bots.fugubot1);
        await shiftOut(bots.fugubot1, noWeaponOpen.window, GEAR_WEAPON, "mace");
        await closeWindow(bots.fugubot1);
        await ctx.sleep(300);
        await tryAttribute(WOLF, [
          ["minecraft:attack_damage", 0],
          ["minecraft:generic.attack_damage", 0],
        ]);

        const plainOut = await measureLoss(ZOMBIE, 4, WOLF, prepareZombie);
        if (!(plainOut.loss >= 1)) {
          throw new Error(`unarmed wolf hit did nothing: ${plainOut.loss}`);
        }

        const maceOpen = await openGear(bots.fugubot1);
        const maceWin = liveWindow(bots.fugubot1, maceOpen.window);
        await cursorPlace(bots.fugubot1, maceWin, slotOf(maceWin, "mace", 27), GEAR_WEAPON, "mace");
        await closeWindow(bots.fugubot1);
        await ctx.sleep(300);
        await tryAttribute(WOLF, [
          ["minecraft:attack_damage", 0],
          ["minecraft:generic.attack_damage", 0],
        ]);

        const maceOut = await measureLoss(ZOMBIE, 4, WOLF, prepareZombie);
        assertNear(
          maceOut.loss,
          plainOut.loss + MACE_BONUS,
          0.6,
          "mace outgoing bonus",
          `plain=${plainOut.loss} withMace=${maceOut.loss}`
        );
        await rcon(`kill ${ZOMBIE}`);

        return `in: ${plainIn.loss}->${armoredIn.loss} (expected ${expectedIn}) | out: ${plainOut.loss}->${maceOut.loss} (+${MACE_BONUS})`;
      },
      120_000
    );

    // 4. Allay & Axolotl contract + 54-slot PetHubGui
    await ctx.step(
      "Allay & Axolotl contract + /pet classic 54-slot hub",
      async () => {
        await clearBot(bots.fugubot1);
        await tp(bots.fugubot1, {
          x: state.platform.standX,
          y: state.platform.standY,
          z: state.platform.standZ,
        });
        await summonWild("allay", state.allayAt, ALLAY_NAME);
        await summonWild("axolotl", state.axolotlAt, AXOLOTL_NAME, ",Air:6000s");
        await ctx.sleep(400);

        await give(bots.fugubot1, "minecraft:amethyst_shard", "amethyst_shard", 1);
        await give(bots.fugubot1, "minecraft:tropical_fish", "tropical_fish", 1);

        // Contract Allay
        await holdItem(bots.fugubot1, "amethyst_shard");
        const allayMob = await waitMob(bots.fugubot1, "allay");
        bots.fugubot1.setControlState("sneak", true);
        await ctx.sleep(350);
        const allayContract = ctx.bots.waitMessage(
          bots.fugubot1,
          (line) => line.includes("アレイ") && line.includes("契約しました"),
          8_000
        );
        allayContract.catch(() => {});
        try {
          for (let attempt = 1; attempt <= 3; attempt += 1) {
            await sneakUse(bots.fugubot1, allayMob);
            const got = await Promise.race([allayContract.catch(() => null), ctx.sleep(1500).then(() => null)]);
            if (got) break;
          }
          await allayContract;
        } finally {
          bots.fugubot1.setControlState("sneak", false);
        }

        // Contract Axolotl
        await holdItem(bots.fugubot1, "tropical_fish");
        const axolotlMob = await waitMob(bots.fugubot1, "axolotl");
        bots.fugubot1.setControlState("sneak", true);
        await ctx.sleep(350);
        const axolotlContract = ctx.bots.waitMessage(
          bots.fugubot1,
          (line) => line.includes("ウーパールーパー") && line.includes("契約しました"),
          8_000
        );
        axolotlContract.catch(() => {});
        try {
          for (let attempt = 1; attempt <= 3; attempt += 1) {
            await sneakUse(bots.fugubot1, axolotlMob);
            const got = await Promise.race([axolotlContract.catch(() => null), ctx.sleep(1500).then(() => null)]);
            if (got) break;
          }
          await axolotlContract;
        } finally {
          bots.fugubot1.setControlState("sneak", false);
        }

        await ctx.sleep(300);
        const allayOwnerRaw = await rcon(`data get entity ${ALLAY} BukkitValues."${KEY_OWNER}"`);
        const axolotlOwnerRaw = await rcon(`data get entity ${AXOLOTL} BukkitValues."${KEY_OWNER}"`);
        if (!allayOwnerRaw.includes(state.ownerUuid)) {
          throw new Error(`Allay missing pet_owner PDC: ${allayOwnerRaw}`);
        }
        if (!axolotlOwnerRaw.includes(state.ownerUuid)) {
          throw new Error(`Axolotl missing pet_owner PDC: ${axolotlOwnerRaw}`);
        }
        state.allayUuid = intsToUuid(await rcon(`data get entity ${ALLAY} UUID`));
        state.axolotlUuid = intsToUuid(await rcon(`data get entity ${AXOLOTL} UUID`));

        // Open /pet classic 54-slot PetHubGui
        const hubWin = await openByChat(bots.fugubot1, "/pet classic", "ペット管理ハブ");
        if (hubWin.inventoryStart !== 54) {
          throw new Error(`PetHubGui inventoryStart=${hubWin.inventoryStart}, expected 54`);
        }
        const liveHub = liveWindow(bots.fugubot1, hubWin);
        const cardNames = [];
        for (let s = HUB_CARDS_START; s <= HUB_CARDS_END; s += 1) {
          const item = liveHub.slots[s];
          if (item) cardNames.push(`${item.name}:${itemBlob(item)}`);
        }
        const joinedCards = cardNames.join(" || ");
        for (const expectedName of [WOLF_NAME, ALLAY_NAME, AXOLOTL_NAME]) {
          if (!joinedCards.includes(expectedName)) {
            throw new Error(`PetHubGui missing ${expectedName}: ${slotDump(liveHub, HUB_CARDS_START, HUB_CARDS_END + 1)}`);
          }
        }

        await frame(bots.fugubot1, nearest(bots.fugubot1, "wolf"), "pet-hub-54slot", 0.6);
        await closeWindow(bots.fugubot1);
        return `allay=${state.allayUuid} axolotl=${state.axolotlUuid} hubCards=3`;
      },
      90_000
    );

    // 5. Carry / Backpack / Shift+F
    await ctx.step(
      "Carry / Backpack / Shift+F",
      async () => {
        await clearBot(bots.fugubot1);
        await tp(bots.fugubot1, {
          x: state.platform.standX,
          y: state.platform.standY,
          z: state.platform.standZ,
        });

        const opened = await openGear(bots.fugubot1);
        await waitSlotName(bots.fugubot1, opened.window, GEAR_CARRY, "lead");
        await waitSlotName(bots.fugubot1, opened.window, GEAR_BACKPACK, "bundle");

        // Carry ON
        const heardCarryUp = ctx.bots.waitMessage(
          bots.fugubot1,
          (line) => line.includes("抱っこしました"),
          8_000
        );
        await click(bots.fugubot1, GEAR_CARRY, 0, 0);
        const carryUp = strip(await heardCarryUp);
        await waitCarried(true);

        // Carry OFF
        const heardCarryDown = ctx.bots.waitMessage(
          bots.fugubot1,
          (line) => line.includes("下ろしました"),
          8_000
        );
        await click(bots.fugubot1, GEAR_CARRY, 0, 0);
        const carryDown = strip(await heardCarryDown);
        await waitCarried(false);

        // Backpack ON
        const heardPackOn = ctx.bots.waitMessage(
          bots.fugubot1,
          (line) => line.includes("背中リュックに装着しました"),
          8_000
        );
        await click(bots.fugubot1, GEAR_BACKPACK, 0, 0);
        const packOn = strip(await heardPackOn);
        await closeWindow(bots.fugubot1);
        await ctx.sleep(400);

        const bpPdc = await pdcHas(state.wolfUuid, KEY_BACKPACK);
        if (!bpPdc.ok) {
          throw new Error(`wolf missing pet_backpack PDC: ${bpPdc.raw}`);
        }
        await tp(bots.fugubot2, state.camera);
        await frame(bots.fugubot2, bots.fugubot1.entity, "pet-backpack", 1.2);

        // Shift+F dismount (PlayerSwapHandItemsEvent while sneaking)
        await ctx.sleep(300);
        bots.fugubot1.physicsEnabled = true;
        bots.fugubot1.setControlState("sneak", true);
        await ctx.sleep(350);
        const heardSwapDismount = ctx.bots.waitMessage(
          bots.fugubot1,
          (line) => line.includes("ペットを下ろしました"),
          8_000
        );
        heardSwapDismount.catch(() => {});
        let swapLine = "";
        try {
          for (let attempt = 1; attempt <= 3; attempt += 1) {
            const seq = ((bots.fugubot1._b169SwapSeq || 0) + 1) & 65535;
            bots.fugubot1._b169SwapSeq = seq;
            bots.fugubot1._client.write("block_dig", {
              status: 6,
              location: { x: 0, y: 0, z: 0 },
              face: 0,
              sequence: seq,
            });
            const got = await Promise.race([
              heardSwapDismount.catch(() => null),
              ctx.sleep(1500).then(() => null),
            ]);
            if (got) {
              swapLine = strip(got);
              break;
            }
          }
          if (!swapLine) {
            swapLine = strip(await heardSwapDismount);
          }
        } finally {
          bots.fugubot1.setControlState("sneak", false);
          bots.fugubot1.physicsEnabled = false;
        }

        await ctx.sleep(350);
        const bpAfter = await pdcHas(state.wolfUuid, KEY_BACKPACK);
        if (bpAfter.ok) {
          throw new Error(`pet_backpack PDC still set after Shift+F: ${bpAfter.raw}`);
        }

        await rcon(`tp ${WOLF} ${fmt(state.wolfAt)}`);
        await rcon(`data merge entity ${WOLF} {NoAI:1b,Sitting:1b}`);
        await ctx.sleep(250);
        return `carry=(${carryUp} / ${carryDown}) backpack=(${packOn}) shiftF=${swapLine}`;
      },
      60_000
    );

    // 6. Bond XP growth & Friendly-Fire protection
    await ctx.step(
      "Bond XP growth & Friendly-Fire protection",
      async () => {
        await summonZombieForWolf();
        const heardLv2 = ctx.bots.waitMessage(
          bots.fugubot1,
          (line) => line.includes("の絆レベルが Lv.2 に上がった！"),
          15_000
        );
        heardLv2.catch(() => {});

        // Step 3 already dealt 2 hits (+20 XP); 2 hits + 1 kill (+40 XP) reaches Lv.2 (50 XP needed).
        await measureLoss(ZOMBIE, 10, WOLF, prepareZombie);
        const waitMs = (hurtAt.get(ZOMBIE) || 0) + HURT_GAP_MS - Date.now();
        if (waitMs > 0) await ctx.sleep(waitMs);
        await rcon(`damage ${ZOMBIE} 200 minecraft:mob_attack by ${WOLF}`);
        hurtAt.set(ZOMBIE, Date.now());

        let lvMsg = await Promise.race([
          heardLv2.catch(() => null),
          ctx.sleep(2_000).then(() => null),
        ]);
        if (!lvMsg) {
          await summonZombieForWolf();
          await ctx.sleep(HURT_GAP_MS);
          await rcon(`damage ${ZOMBIE} 200 minecraft:mob_attack by ${WOLF}`);
          lvMsg = await heardLv2;
        }
        await rcon(`kill ${ZOMBIE}`);
        await ctx.sleep(300);

        // Verify Lv.2 in 27-slot GUI info badge & summary
        const checkOpen = await openGear(bots.fugubot1);
        const checkWin = liveWindow(bots.fugubot1, checkOpen.window);
        const infoBlob = itemBlob(checkWin.slots[GEAR_PET_INFO]);
        const sumBlob = itemBlob(checkWin.slots[GEAR_SUMMARY]);
        await closeWindow(bots.fugubot1);
        if (!infoBlob.includes("Lv.2") || !sumBlob.includes("Lv.2")) {
          throw new Error(`Bond Lv.2 not reflected in GUI info=${infoBlob.slice(0, 120)} sum=${sumBlob.slice(0, 120)}`);
        }

        // Friendly-Fire protection: fugubot1 melee hit on own wolf must deal 0 damage
        await tp(bots.fugubot1, {
          x: state.wolfAt.x - 1.2,
          y: state.wolfAt.y,
          z: state.wolfAt.z,
        });
        await emptyHand(bots.fugubot1);
        const wolfMob = await waitMob(bots.fugubot1, "wolf");
        const hpBefore = await readHealth(WOLF);
        await bots.fugubot1.lookAt(wolfMob.position.offset(0, 0.5, 0), true);
        await ctx.sleep(150);
        bots.fugubot1.attack(wolfMob);
        await ctx.sleep(350);
        bots.fugubot1.attack(wolfMob);
        await ctx.sleep(500);
        const hpAfter = await readHealth(WOLF);
        if (hpAfter.value !== hpBefore.value) {
          throw new Error(`friendly-fire damaged own wolf: ${hpBefore.value} -> ${hpAfter.value}`);
        }

        return `${strip(lvMsg)} | friendlyFire=0_loss (${hpBefore.value}->${hpAfter.value})`;
      },
      90_000
    );

    // 7. Death -> Soul Sanctuary -> Shard Revive & Free Reclaim
    await ctx.step(
      "Death -> Soul Sanctuary -> Shard Revive & Free Reclaim",
      async () => {
        await tp(bots.fugubot1, {
          x: state.platform.standX,
          y: state.platform.standY,
          z: state.platform.standZ,
        });
        await rcon(`tp ${WOLF} ${fmt(state.wolfAt)}`);
        await ctx.sleep(300);

        const preKeys = await requireKeys(state.wolfUuid, {
          head: KEY_HEAD,
          chest: KEY_CHEST,
          weapon: KEY_WEAPON,
        });
        if (!preKeys.head.ok || !preKeys.chest.ok || !preKeys.weapon.ok) {
          throw new Error("gear missing before Soul Sanctuary death test");
        }
        const deathPos = parsePos(await rcon(`data get entity ${state.wolfUuid} Pos`)) || state.wolfAt;

        const heardSoul = ctx.bots.waitMessage(
          bots.fugubot1,
          (line) => line.includes("魂の控えに保護されました"),
          10_000
        );
        heardSoul.catch(() => {});
        await rcon(`damage ${state.wolfUuid} 1000`);
        await ctx.sleep(500);
        const stillAlive = await rcon(`data get entity ${state.wolfUuid} Health`);
        if (!missingNbt(stillAlive) && (lastNumber(stillAlive) ?? 1) > 0) {
          await rcon(`damage ${state.wolfUuid} 1000 minecraft:mob_attack`);
        }
        const soulNotice = strip(await heardSoul);
        await ctx.sleep(900);

        const ground = await groundNames(deathPos);
        if (/iron_helmet|iron_chestplate|mace/.test(ground)) {
          throw new Error(`Soul Sanctuary failed: gear dropped on ground (${ground.slice(0, 220)})`);
        }

        // Verify /pet classic Soul tab shows the fallen wolf with 3 saved gear pieces & Lv.2
        const hubWin = await openByChat(bots.fugubot1, "/pet classic", "ペット管理ハブ");
        await click(bots.fugubot1, HUB_TAB_SOUL, 0, 0);
        const soulWolfItem = await waitSlotName(bots.fugubot1, hubWin, HUB_CARDS_START, "wolf_spawn_egg");
        const soulBlob = itemBlob(soulWolfItem);
        if (!soulBlob.includes(WOLF_NAME) || !soulBlob.includes("保管装備: 3") || !soulBlob.includes("Lv.2")) {
          throw new Error(`Soul tab wolf card unexpected: ${soulBlob.slice(0, 320)}`);
        }
        await closeWindow(bots.fugubot1);

        // Give Soul Shard via RCON and revive via /pet revive
        await clearBot(bots.fugubot1);
        await rcon("pet admin shard fugubot1 1");
        const shardDeadline = Date.now() + 6_000;
        while (Date.now() < shardDeadline && countItem(bots.fugubot1, "echo_shard") < 1) {
          await ctx.sleep(150);
        }
        if (countItem(bots.fugubot1, "echo_shard") !== 1) {
          throw new Error(`shard not received: count=${countItem(bots.fugubot1, "echo_shard")}`);
        }

        const reviveReply = await chatCommand(
          bots.fugubot1,
          "/pet revive",
          (line) => line.includes("完全蘇生しました"),
          20_000
        );
        await ctx.sleep(400);
        if (countItem(bots.fugubot1, "echo_shard") !== 0) {
          throw new Error(`shard not consumed: left=${countItem(bots.fugubot1, "echo_shard")}`);
        }

        const revivedMob = await waitMob(bots.fugubot1, "wolf", 8_000);
        await rcon(
          `execute positioned ${fmt(bots.fugubot1.entity.position)} run tag @e[type=minecraft:wolf,distance=..10,sort=nearest,limit=1] add ${TAG}`
        );
        await rcon(`data merge entity ${WOLF} {NoAI:1b,Sitting:1b}`);
        state.revivedWolfUuid = intsToUuid(await rcon(`data get entity ${WOLF} UUID`));
        if (!state.revivedWolfUuid || state.revivedWolfUuid === state.wolfUuid) {
          throw new Error(`revived wolf UUID invalid: old=${state.wolfUuid} new=${state.revivedWolfUuid}`);
        }

        const postKeys = await requireKeys(state.revivedWolfUuid, {
          head: KEY_HEAD,
          chest: KEY_CHEST,
          weapon: KEY_WEAPON,
        });
        if (!postKeys.head.ok || !postKeys.chest.ok || !postKeys.weapon.ok) {
          throw new Error(
            `revived wolf missing gear PDC head=${postKeys.head.ok} chest=${postKeys.chest.ok} weapon=${postKeys.weapon.ok}`
          );
        }

        // Confirm Bond Lv.2 intact on revived wolf
        const revivedGearOpen = await openGear(bots.fugubot1);
        const revivedWin = liveWindow(bots.fugubot1, revivedGearOpen.window);
        const revivedInfo = itemBlob(revivedWin.slots[GEAR_PET_INFO]);
        await closeWindow(bots.fugubot1);
        if (!revivedInfo.includes("Lv.2")) {
          throw new Error(`revived wolf lost Bond Lv.2: ${revivedInfo.slice(0, 200)}`);
        }

        await tp(bots.fugubot2, state.camera);
        await frame(bots.fugubot2, revivedMob, "pet-revived", 0.6);

        // Verify Free Reclaim on Soul Sanctuary (kill revived wolf -> right-click Soul card)
        const heardSoul2 = ctx.bots.waitMessage(
          bots.fugubot1,
          (line) => line.includes("魂の控えに保護されました"),
          10_000
        );
        heardSoul2.catch(() => {});
        await rcon(`damage ${state.revivedWolfUuid} 1000`);
        await heardSoul2;
        await ctx.sleep(400);

        const reclaimHub = await openByChat(bots.fugubot1, "/pet classic", "ペット管理ハブ");
        await click(bots.fugubot1, HUB_TAB_SOUL, 0, 0);
        await waitSlotName(bots.fugubot1, reclaimHub, HUB_CARDS_START, "wolf_spawn_egg");
        const heardReclaim = ctx.bots.waitMessage(
          bots.fugubot1,
          (line) => line.includes("無料で回収しました"),
          8_000
        );
        heardReclaim.catch(() => {});
        await click(bots.fugubot1, HUB_CARDS_START, 1, 0);
        const reclaimLine = strip(await heardReclaim);
        await closeWindow(bots.fugubot1);
        await ctx.sleep(300);

        for (const piece of ["iron_helmet", "iron_chestplate", "mace"]) {
          if (countItem(bots.fugubot1, piece) !== 1) {
            throw new Error(`free reclaim missing ${piece} in inventory`);
          }
        }

        return `soul=${soulNotice} | revive=${reviveReply} | reclaim=${reclaimLine}`;
      },
      120_000
    );
  } finally {
    for (const bot of [bots.fugubot1, bots.fugubot2]) {
      if (!bot) continue;
      try {
        bot.physicsEnabled = false;
        bot.setControlState("sneak", false);
      } catch {
        // ignore
      }
      try {
        if (bot.currentWindow) bot.closeWindow(bot.currentWindow);
      } catch {
        // ignore
      }
    }
    try {
      await rcon(`ride @e[tag=${TAG}] dismount`);
    } catch {
      // ignore
    }
    try {
      await rcon(`kill @e[tag=${TAG}]`);
      if (state.revivedWolfUuid) {
        await rcon(`kill ${state.revivedWolfUuid}`);
      }
    } catch {
      // ignore
    }
    await ctx.sleep(400);
    try {
      if (bots.fugubot1 && bots.fugubot1.entity) {
        await releaseSoulPets(bots.fugubot1, "B169");
      }
    } catch (err) {
      ctx.note(`soul cleanup: ${err.message}`);
    }
    for (const pos of [
      state.wolfAt,
      state.platform && { x: state.platform.standX, y: state.platform.standY, z: state.platform.standZ },
    ]) {
      if (!pos) continue;
      try {
        await rcon(`execute positioned ${fmt(pos)} run kill @e[type=minecraft:item,distance=..28]`);
      } catch {
        // ignore
      }
    }
    for (const name of ["fugubot1", "fugubot2"]) {
      try {
        await rcon(`effect clear ${name}`);
        await rcon(`clear ${name}`);
      } catch {
        // ignore
      }
    }
    try {
      await removePlatform();
    } catch (err) {
      ctx.note(`platform cleanup: ${err.message}`);
    }
    if (state.difficultyChanged && state.difficulty) {
      try {
        await rcon(`difficulty ${state.difficulty}`);
      } catch (err) {
        ctx.note(`difficulty restore failed: ${err.message}`);
      }
    }
  }
}
