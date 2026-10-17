import crypto from "node:crypto";

// Pet gear on the verify server (B-069).
// fugubot1 owns a sitting wolf. fugubot2 is the non-owner and the camera.
// fugubot3 is unused. Nobody is opped; console RCON issues every command.
//
// Chest-window slots: 0 head, 1 chest, 2 legs, 3 weapon, 4 summary, 5 carry.
// Player inventory is 9-35 and the hotbar is 36-44.
// Saved gear is BukkitValues fuguplayerux:pet_gear_head|chest|legs|weapon.
// Iron helmet (2) + iron chestplate (6) use the vanilla armor formula, not the old 12%.
// An iron sword's tooltip attack is 6, and the pet adds all of it.
// Outgoing hits use `damage <zombie> 4 minecraft:mob_attack by <wolf>`, which raises
// the same EntityDamageByEntityEvent (ENTITY_ATTACK) as a melee swing. Wolf AI is not used.
// Armor is not rendered, and a wolf does not show a held sword. Screenshots are still taken.
// Nautilus is the same horse-family refusal as the horse and is not summoned.

export const budgetMs = 10 * 60 * 1000;

const TAG = "fugu_petgear";
const WOLF = `@e[type=minecraft:wolf,tag=${TAG},limit=1]`;
const ZOMBIE = `@e[type=minecraft:zombie,tag=${TAG},limit=1]`;
const HORSE = `@e[type=minecraft:horse,tag=${TAG},limit=1]`;
const KEY_HEAD = "fuguplayerux:pet_gear_head";
const KEY_CHEST = "fuguplayerux:pet_gear_chest";
const KEY_WEAPON = "fuguplayerux:pet_gear_weapon";
const SWORD_BONUS = 6;

function vanillaLeft(damage, armor, toughness) {
  const denom = 2 + toughness / 4;
  const points = Math.min(20, Math.max(armor / 5, armor - damage / denom));
  return round3(damage * (1 - points / 25));
}
const HURT_GAP_MS = 1300;

function strip(text) {
  return String(text ?? "").replace(/§./g, "");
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

function round3(value) {
  return Math.round(value * 1000) / 1000;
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
    // keep the JSON form as well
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

export async function run(ctx) {
  const bots = {};
  const state = {
    platform: null,
    difficulty: null,
    difficultyChanged: false,
    ownerUuid: "",
    ownerInts: [],
    wolfAt: null,
    camera: null,
    wolfUuid: "",
  };
  const hurtAt = new Map();

  async function rcon(command) {
    return strip(await ctx.rcon.command(command));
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

  async function give(bot, itemId, count = 1) {
    const name = itemId.replace("minecraft:", "");
    const before = countItem(bot, name);
    const reply = await rcon(`give ${bot.username} ${itemId} ${count}`);
    const deadline = Date.now() + 8_000;
    let have = before;
    while (Date.now() < deadline) {
      have = countItem(bot, name);
      if (have >= before + count) return reply;
      await ctx.sleep(150);
    }
    throw new Error(`give ${itemId} stuck at ${have} (wanted ${before + count}): ${reply}`);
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

  // mineflayer activateEntity writes use_entity with hand:0 and sneaking:false.
  // Protocol 26.1 maps hand to "main_hand"/"off_hand" and the plugin only opens on sneak,
  // so that packet never becomes a sneaking main-hand interact.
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
      if (mob && mob.position.distanceTo(bot.entity.position) < 6) return mob;
      await ctx.sleep(150);
    }
    const names = Object.values(bot.entities)
      .filter((entity) => entity && entity.name && entity !== bot.entity)
      .map((entity) => entity.name)
      .slice(0, 12)
      .join(",");
    throw new Error(`no ${kind} within 6 blocks of ${bot.username} (${names || "no entities"})`);
  }

  function waitWindow(bot, timeoutMs = 8_000) {
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        bot.removeListener("windowOpen", onOpen);
        reject(new Error("window timeout"));
      }, timeoutMs);
      function onOpen(window) {
        clearTimeout(timer);
        bot.removeListener("windowOpen", onOpen);
        resolve(window);
      }
      bot.once("windowOpen", onOpen);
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
      if (seen === name) return seen;
      await ctx.sleep(150);
    }
    const current = liveWindow(bot, window);
    throw new Error(`slot ${slot} is ${seen}, expected ${name}; top=${slotDump(current, 0, 9)}`);
  }

  async function cursorPlace(bot, window, from, dest, name) {
    await click(bot, from, 0, 0);
    await ctx.sleep(200);
    await click(bot, dest, 0, 0);
    await ctx.sleep(300);
    await waitSlotName(bot, window, dest, name);
  }

  async function shiftInto(bot, window, from, dest, name) {
    await click(bot, from, 0, 1);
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
      `shift-out ${name} from ${slot} inv=${countItem(bot, name)} top=${slotDump(current, 0, 9)}`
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
    const pending = waitWindow(bot, 8_000);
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
      if (start != null && start !== 9) {
        throw new Error(`inventoryStart ${start}, expected 9`);
      }
      return { window: winner.window, title, mob };
    } finally {
      bot.setControlState("sneak", false);
    }
  }

  async function refusalClick(bot, kind, needle) {
    await clearBot(bot);
    await emptyHand(bot);
    const hand = await serverHand(bot.username);
    if (hand) throw new Error(`${bot.username} SelectedItem: ${hand}`);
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
        ctx.note(`sneak-use ${kind} attempt ${attempt} got no chat`);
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
    ctx.note(`pdc path unexpected for ${key}: ${raw.slice(0, 140)}`);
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
    // Instant Health damages undead, so a heal potion deletes the zombie before the hit.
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
    const command = by
      ? `damage ${selector} ${amount} minecraft:mob_attack by ${by}`
      : `damage ${selector} ${amount} minecraft:mob_attack`;
    const reply = await rcon(command);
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
    const later = samples.length ? samples[samples.length - 1] : measured;
    ctx.note(
      `hit amount=${amount}${by ? " by wolf" : ""} loss=${loss} samples=${samples.join(",")} reply=${reply.slice(0, 100)}`
    );
    if (measured - later > 0.2) {
      ctx.note(`later drop in the same window ${measured} -> ${later} (not counted)`);
    }
    ctx.note(`health ${h0.raw} -> ${measured}`);
    if (measured <= 0) throw new Error(`entity died from ${amount}: ${reply} ${h0.raw} -> ${measured}`);
    return { h0, h1, loss, reply };
  }

  async function groundNames(pos) {
    const command = (path) =>
      `execute positioned ${fmt(pos)} as @e[type=minecraft:item,distance=..8] run data get entity @s ${path}`;
    const raw = await rcon(command("Item.id"));
    if (/iron_/.test(raw) || !/Can't get|found nothing|Unknown/i.test(raw)) return raw;
    const alt = await rcon(command("item.id"));
    return `${raw} || ${alt}`;
  }

  async function pollGround(pos, ids, timeoutMs = 6_000) {
    const started = Date.now();
    let raw = "";
    while (Date.now() - started < timeoutMs) {
      raw = await groundNames(pos);
      if (ids.every((id) => raw.includes(id))) return raw;
      await ctx.sleep(300);
    }
    return raw;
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

  async function placePlatform(bot) {
    const spots = [
      [25000, 220, 25000],
      [25000, 180, 25000],
      [25000, 140, 25000],
      [20000, 200, 20000],
    ];
    for (const [x, y, z] of spots) {
      await rcon(`tp ${bot.username} ${x} ${y} ${z}`);
      await ctx.sleep(400);
      const below = await rcon(`execute at ${bot.username} if block ~ ~-1 ~ minecraft:air`);
      const feet = await rcon(`execute at ${bot.username} if block ~ ~ ~ minecraft:air`);
      const head = await rcon(`execute at ${bot.username} if block ~ ~1 ~ minecraft:air`);
      const above = await rcon(`execute at ${bot.username} if block ~ ~2 ~ minecraft:air`);
      ctx.note(`spot ${x} ${y} ${z}: ${below} | ${feet} | ${head} | ${above}`);
      if ([below, feet, head, above].every((line) => passed(line))) {
        state.platform = {
          x1: x - 4,
          y: y - 1,
          z1: z - 4,
          x2: x + 4,
          z2: z + 4,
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
    throw new Error("no clear spot for the pet platform");
  }

  async function removePlatform() {
    const platform = state.platform;
    if (!platform) return;
    await rcon(
      `fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:air`
    );
    state.platform = null;
  }

  async function summonOwned(kind, pos, extra) {
    const ints = state.ownerInts.join(",");
    const reply = await rcon(
      `summon minecraft:${kind} ${fmt(pos)} {Tags:["${TAG}","boss"],PersistenceRequired:1b,Tame:1b,Owner:[I;${ints}]${extra}}`
    );
    if (/error|unknown|incorrect|failed|失敗/i.test(reply)) {
      throw new Error(`summon ${kind}: ${reply}`);
    }
    ctx.note(`summon ${kind}: ${reply.slice(0, 160)}`);
    return reply;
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

  try {
    await ctx.step("plugin up", async () => {
      const line = await ctx.log.waitFor(/FuguPlayerUx enabled/, 30_000);
      return line.match(/FuguPlayerUx enabled[^\r\n]*/)?.[0] || line;
    }, 40_000);

    await ctx.step(
      "platform and sitting wolf",
      async () => {
        await rcon(`kill @e[tag=${TAG}]`);
        state.difficulty = difficultyName(await rcon("difficulty"));
        for (const name of ["fugubot1", "fugubot2"]) {
          bots[name] = await ctx.bots.join(name, 90_000);
          bots[name].physicsEnabled = false;
          await rcon(`gamemode survival ${name}`);
          await rcon(`effect clear ${name}`);
          await rcon(`clear ${name}`);
          await rcon(`effect give ${name} minecraft:resistance 1000000 1 true`);
          await rcon(`effect give ${name} minecraft:slow_falling 1000000 0 true`);
        }
        const spot = await placePlatform(bots.fugubot1);
        state.ownerUuid = playerUuid(bots.fugubot1);
        const fromBot = normalizeUuid(bots.fugubot1.uuid);
        const offline = offlineUuid("fugubot1");
        if (fromBot && offline && fromBot !== offline) {
          ctx.note(`fugubot1 uuid bot=${fromBot} offline=${offline} using=${state.ownerUuid}`);
        }
        state.ownerInts = uuidToInts(state.ownerUuid);
        state.wolfAt = {
          x: state.platform.standX + 1.3,
          y: state.platform.standY,
          z: state.platform.standZ,
        };
        state.camera = {
          x: state.platform.standX + 3,
          y: state.platform.standY,
          z: state.platform.standZ + 3,
        };
        await summonOwned(
          "wolf",
          state.wolfAt,
          `,NoAI:1b,Sitting:1b,CustomName:{text:"オオカミ"},CustomNameVisible:0b`
        );
        await ctx.sleep(600);
        const ownerRaw = await rcon(`data get entity ${WOLF} Owner`);
        if (!intsIn(ownerRaw, state.ownerInts)) {
          throw new Error(`owner ${ownerRaw} expected [I;${state.ownerInts.join(",")}]`);
        }
        let sitting = await rcon(`data get entity ${WOLF} Sitting`);
        if (!/1b|\btrue\b/i.test(sitting)) {
          await rcon(`data merge entity ${WOLF} {Sitting:1b}`);
          await ctx.sleep(200);
          sitting = await rcon(`data get entity ${WOLF} Sitting`);
        }
        if (!/1b|\btrue\b/i.test(sitting)) throw new Error(`wolf not sitting: ${sitting}`);
        const nameRaw = await rcon(`data get entity ${WOLF} CustomName`);
        if (!nameRaw.includes("オオカミ")) throw new Error(`custom name: ${nameRaw}`);
        // Summon NBT sets Tame/Owner but does not run Wolf.setTamed, so max health stays at the wild 8.
        const maxHealth = await tryAttribute(WOLF, [
          ["minecraft:max_health", 20],
          ["minecraft:generic.max_health", 20],
        ]);
        const healed = await rcon(`data merge entity ${WOLF} {Health:20f}`);
        ctx.note(`wolf max health ${maxHealth}; heal ${healed.slice(0, 120)}`);
        await ctx.sleep(200);
        const health = await readHealth(WOLF);
        if (health.value < 16) {
          throw new Error(`wolf health ${health.value} (tamed wolves are 20): ${health.raw}`);
        }
        const uuidRaw = await rcon(`data get entity ${WOLF} UUID`);
        state.wolfUuid = intsToUuid(uuidRaw);
        if (!state.wolfUuid) throw new Error(`wolf uuid: ${uuidRaw}`);
        await tp(bots.fugubot2, state.camera);
        const wolf = await waitMob(bots.fugubot1, "wolf");
        ctx.note(`wolf client id=${wolf.id} uuid=${state.wolfUuid} sitting=${sitting}`);
        return `difficulty=${state.difficulty} spot=${spot} owner=${state.ownerUuid} health=${health.value} sitting ok`;
      },
      180_000
    );

    await ctx.step("non-owner refused", async () => {
      await tp(bots.fugubot2, {
        x: state.wolfAt.x,
        y: state.wolfAt.y,
        z: state.wolfAt.z + 1.2,
      });
      const result = await refusalClick(bots.fugubot2, "wolf", "それはあなたのペットではありません");
      if (result.window) {
        const title = result.title;
        try {
          bots.fugubot2.closeWindow(result.window);
        } catch (err) {
          ctx.note(`close non-owner window: ${err.message}`);
        }
        throw new Error(`non-owner window opened: ${title || "(untitled)"}`);
      }
      if (!result.line.includes("それはあなたのペットではありません")) {
        throw new Error(`non-owner line: ${result.line}`);
      }
      await tp(bots.fugubot2, state.camera);
      return result.line;
    }, 40_000);

    await ctx.step("store helmet and sword", async () => {
      await clearBot(bots.fugubot1);
      await tp(bots.fugubot1, {
        x: state.platform.standX,
        y: state.platform.standY,
        z: state.platform.standZ,
      });
      await give(bots.fugubot1, "minecraft:iron_helmet", 1);
      await give(bots.fugubot1, "minecraft:iron_sword", 1);
      const opened = await openGear(bots.fugubot1);
      await waitSlotName(bots.fugubot1, opened.window, 0, "gray_stained_glass_pane");
      await waitSlotName(bots.fugubot1, opened.window, 3, "gray_stained_glass_pane");
      await waitSlotName(bots.fugubot1, opened.window, 4, "paper");
      await waitSlotName(bots.fugubot1, opened.window, 5, "lead");
      const window = liveWindow(bots.fugubot1, opened.window);
      if (slotOf(window, "iron_helmet", 9) !== 36) {
        throw new Error(`helmet not at protocol 36: ${slotDump(window, 9, 45)}`);
      }
      if (slotOf(window, "iron_sword", 9) !== 37) {
        throw new Error(`sword not at protocol 37: ${slotDump(window, 9, 45)}`);
      }
      await cursorPlace(bots.fugubot1, window, 36, 0, "iron_helmet");
      await shiftInto(bots.fugubot1, window, 37, 3, "iron_sword");
      const wolfSeen = nearest(bots.fugubot1, "wolf");
      await frame(bots.fugubot1, wolfSeen, "装備画面", 0.6);
      await closeWindow(bots.fugubot1);
      await ctx.sleep(400);
      const keys = await requireKeys(state.wolfUuid, { head: KEY_HEAD, weapon: KEY_WEAPON });
      if (!keys.head.ok || !keys.weapon.ok) {
        throw new Error(`missing saved gear head=${keys.head.ok} weapon=${keys.weapon.ok}`);
      }
      const deadline = Date.now() + 4_000;
      let left = "";
      while (Date.now() < deadline) {
        const items = bots.fugubot1.inventory.items();
        left = items.map((item) => `${item.name}x${item.count}`).join(",") || "(empty)";
        if (items.length === 0) break;
        await ctx.sleep(150);
      }
      if (bots.fugubot1.inventory.items().length !== 0) {
        throw new Error(`inventory after store ${left} (given 1 helmet + 1 sword, both keys present)`);
      }
      const ground = await groundNames(state.wolfAt);
      if (/iron_helmet|iron_sword/.test(ground)) {
        throw new Error(`gear duplicated on the ground: ${ground.slice(0, 200)}`);
      }
      await tp(bots.fugubot2, state.camera);
      const wolf = await waitMob(bots.fugubot2, "wolf");
      await frame(bots.fugubot2, wolf, "装備した狼", 0.6);
      return `title=${opened.title} helmet 36->0 sword shift 37->3 inv empty keys head+weapon`;
    }, 70_000);

    await ctx.step("armor reduces damage taken", async () => {
      const opened = await openGear(bots.fugubot1);
      await waitSlotName(bots.fugubot1, opened.window, 0, "iron_helmet");
      await shiftOut(bots.fugubot1, opened.window, 0, "iron_helmet");
      await closeWindow(bots.fugubot1);
      await ctx.sleep(300);
      const bare = await requireKeys(state.wolfUuid, { head: KEY_HEAD, weapon: KEY_WEAPON });
      if (bare.head.ok) throw new Error("helmet key still set for the unarmored hit");
      if (!bare.weapon.ok) throw new Error("sword key disappeared while removing the helmet");
      const before = await readHealth(WOLF);
      const amount = before.value >= 18 ? 10 : Math.max(4, Math.floor(before.value * 0.45));
      const plain = await measureLoss(WOLF, amount, "", prepareWolf);
      if (!(plain.loss >= 1)) {
        throw new Error(`unarmored hit did nothing: ${plain.reply} ${plain.h0.raw} -> ${plain.h1.raw}`);
      }
      await give(bots.fugubot1, "minecraft:iron_chestplate", 1);
      const again = await openGear(bots.fugubot1);
      const window = liveWindow(bots.fugubot1, again.window);
      const helmetFrom = slotOf(window, "iron_helmet", 9);
      const chestFrom = slotOf(window, "iron_chestplate", 9);
      if (helmetFrom < 9) throw new Error(`helmet not in player inventory: ${slotDump(window, 0, 45)}`);
      if (chestFrom < 9) throw new Error(`chestplate not in player inventory: ${slotDump(window, 0, 45)}`);
      await cursorPlace(bots.fugubot1, window, helmetFrom, 0, "iron_helmet");
      const chestFromNow = slotOf(liveWindow(bots.fugubot1, window), "iron_chestplate", 9);
      if (chestFromNow < 9) throw new Error("chestplate left the inventory before it was placed");
      await cursorPlace(bots.fugubot1, window, chestFromNow, 1, "iron_chestplate");
      await closeWindow(bots.fugubot1);
      await ctx.sleep(300);
      const worn = await requireKeys(state.wolfUuid, { head: KEY_HEAD, chest: KEY_CHEST, weapon: KEY_WEAPON });
      if (!worn.head.ok || !worn.chest.ok || !worn.weapon.ok) {
        throw new Error(
          `armored keys head=${worn.head.ok} chest=${worn.chest.ok} weapon=${worn.weapon.ok}`
        );
      }
      if (countItem(bots.fugubot1, "iron_helmet") !== 0 || countItem(bots.fugubot1, "iron_chestplate") !== 0) {
        throw new Error(
          `armor still in inventory helmet=${countItem(bots.fugubot1, "iron_helmet")} chest=${countItem(bots.fugubot1, "iron_chestplate")}`
        );
      }
      const armored = await measureLoss(WOLF, amount, "", prepareWolf);
      const expected = vanillaLeft(plain.loss, 8, 0);
      const tolerance = Math.max(0.15, plain.loss * 0.025);
      assertNear(
        armored.loss,
        expected,
        tolerance,
        "iron helmet+chestplate taken",
        `plain=${plain.loss} armored=${armored.loss}`
      );
      return `amount=${amount} plain=${plain.loss} armored=${armored.loss} expected=${expected} (armor 8 toughness 0)`;
    }, 90_000);

    await ctx.step("sword adds damage dealt", async () => {
      if (state.difficulty === "peaceful") {
        await rcon("difficulty easy");
        state.difficultyChanged = true;
        ctx.note("difficulty peaceful -> easy so the zombie stays");
      }
      const zombieAt = {
        x: state.wolfAt.x + 20,
        y: state.wolfAt.y + 2,
        z: state.wolfAt.z,
      };
      // Tag boss so LevelledMobs stop-processing leaves this zombie's health alone.
      // The wolf stays NoAI. The zombie is 20 blocks away with no gravity so a melee bite
      // cannot land in the same health sample as the damage command.
      await rcon(`data merge entity ${WOLF} {NoAI:1b,Sitting:1b}`);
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
      const maxHealth = await tryAttribute(ZOMBIE, [
        ["minecraft:max_health", 80],
        ["minecraft:generic.max_health", 80],
      ]);
      const armor = await tryAttribute(ZOMBIE, [
        ["minecraft:armor", 0],
        ["minecraft:generic.armor", 0],
      ]);
      ctx.note(`zombie attributes ${maxHealth} || ${armor}`);
      await rcon(`data merge entity ${ZOMBIE} {Health:80f,Fire:0s}`);
      for (const slot of ["armor.head", "armor.chest", "armor.legs", "armor.feet"]) {
        const reply = await rcon(`item replace entity ${ZOMBIE} ${slot} with minecraft:air`);
        if (/unknown|incorrect|expected/i.test(reply)) {
          ctx.note(`item replace ${slot}: ${reply.slice(0, 120)}`);
          break;
        }
      }
      await rcon(`effect give ${ZOMBIE} minecraft:fire_resistance 300 0 true`);
      const opened = await openGear(bots.fugubot1);
      await waitSlotName(bots.fugubot1, opened.window, 3, "iron_sword");
      await shiftOut(bots.fugubot1, opened.window, 3, "iron_sword");
      await closeWindow(bots.fugubot1);
      await ctx.sleep(300);
      const bare = await pdcHas(state.wolfUuid, KEY_WEAPON);
      if (bare.ok) throw new Error("sword key still set for the unarmed hit");
      // LevelledMobs was adding the wolf's scaled attack on top of the command amount.
      const wolfAttack = await tryAttribute(WOLF, [
        ["minecraft:attack_damage", 0],
        ["minecraft:generic.attack_damage", 0],
      ]);
      ctx.note(`wolf attack_damage ${wolfAttack}`);
      const plain = await measureLoss(ZOMBIE, 4, WOLF, prepareZombie);
      if (!(plain.loss >= 1)) {
        throw new Error(`unarmed wolf hit did nothing: ${plain.reply} ${plain.h0.raw} -> ${plain.h1.raw}`);
      }
      const again = await openGear(bots.fugubot1);
      const window = liveWindow(bots.fugubot1, again.window);
      const swordFrom = slotOf(window, "iron_sword", 9);
      if (swordFrom < 9) throw new Error(`sword not in player inventory: ${slotDump(window, 0, 45)}`);
      await cursorPlace(bots.fugubot1, window, swordFrom, 3, "iron_sword");
      await closeWindow(bots.fugubot1);
      await ctx.sleep(300);
      const worn = await pdcHas(state.wolfUuid, KEY_WEAPON);
      if (!worn.ok) throw new Error(`sword was not saved again: ${worn.raw}`);
      if (countItem(bots.fugubot1, "iron_sword") !== 0) {
        throw new Error("sword still in inventory after it was stored");
      }
      await tryAttribute(WOLF, [
        ["minecraft:attack_damage", 0],
        ["minecraft:generic.attack_damage", 0],
      ]);
      const boosted = await measureLoss(ZOMBIE, 4, WOLF, prepareZombie);
      assertNear(
        boosted.loss,
        plain.loss + SWORD_BONUS,
        0.6,
        "iron sword bonus",
        `plain=${plain.loss} withSword=${boosted.loss}`
      );
      await rcon(`kill ${ZOMBIE}`);
      return `plain=${plain.loss} withSword=${boosted.loss} bonus=${round3(boosted.loss - plain.loss)} via=damage-by-wolf`;
    }, 90_000);

    await ctx.step("carry button", async () => {
      await tp(bots.fugubot1, {
        x: state.platform.standX,
        y: state.platform.standY,
        z: state.platform.standZ,
      });
      const opened = await openGear(bots.fugubot1);
      await waitSlotName(bots.fugubot1, opened.window, 5, "lead");
      const heardUp = ctx.bots.waitMessage(
        bots.fugubot1,
        (line) => line.includes("抱っこ") || line.includes("できません"),
        8_000
      );
      await click(bots.fugubot1, 5, 0, 0);
      const up = strip(await heardUp);
      if (!up.includes("ペットを抱っこしました") || !up.includes("Shift+F")) {
        throw new Error(`carry line: ${up}`);
      }
      const carried = await waitCarried(true);
      await tp(bots.fugubot2, state.camera);
      await frame(bots.fugubot2, bots.fugubot1.entity, "抱っこ", 1.7);
      const heardDown = ctx.bots.waitMessage(bots.fugubot1, (line) => line.includes("下ろしました"), 8_000);
      await click(bots.fugubot1, 5, 0, 0);
      const down = strip(await heardDown);
      if (!down.includes("ペットを下ろしました")) throw new Error(`dismount line: ${down}`);
      const released = await waitCarried(false);
      await closeWindow(bots.fugubot1);
      if (countItem(bots.fugubot1, "lead") > 0) {
        throw new Error("carry button was taken into the inventory");
      }
      ctx.note(`carried ${carried}`);
      ctx.note(`released ${released}`);
      return `up=${up} down=${down}`;
    }, 50_000);

    await ctx.step("death drops gear", async () => {
      await rcon(`ride ${WOLF} dismount`);
      await rcon(`tp ${WOLF} ${fmt(state.wolfAt)}`);
      await tp(bots.fugubot1, {
        x: state.platform.standX - 3,
        y: state.platform.standY,
        z: state.platform.standZ,
      });
      await tp(bots.fugubot2, state.camera);
      await ctx.sleep(300);
      for (const name of ["iron_helmet", "iron_chestplate", "iron_sword"]) {
        if (countItem(bots.fugubot1, name) !== 0) {
          throw new Error(`${name} is still in the inventory before death`);
        }
      }
      const keys = await requireKeys(state.wolfUuid, {
        head: KEY_HEAD,
        chest: KEY_CHEST,
        weapon: KEY_WEAPON,
      });
      if (!keys.head.ok || !keys.chest.ok || !keys.weapon.ok) {
        throw new Error(
          `gear missing before death head=${keys.head.ok} chest=${keys.chest.ok} weapon=${keys.weapon.ok}`
        );
      }
      const posRaw = await rcon(`data get entity ${state.wolfUuid} Pos`);
      const pos = parsePos(posRaw) || state.wolfAt;
      const heard = ctx.bots.waitMessage(bots.fugubot1, (line) => line.includes("が倒れた。装備"), 8_000);
      heard.catch(() => {});
      const hit = await rcon(`damage ${state.wolfUuid} 1000`);
      await ctx.sleep(500);
      let still = await rcon(`data get entity ${state.wolfUuid} Health`);
      if (!missingNbt(still) && (lastNumber(still) ?? 1) > 0) {
        ctx.note(`damage 1000 left the wolf: ${still.slice(0, 120)} (${hit.slice(0, 80)}); retrying mob_attack`);
        await rcon(`damage ${state.wolfUuid} 1000 minecraft:mob_attack`);
      }
      const line = strip(await heard);
      const countMatch = line.match(/装備\s*(\d+)\s*個/);
      if (!countMatch) throw new Error(`death line: ${line}`);
      const count = Number(countMatch[1]);
      if (count !== 3) throw new Error(`death count ${count}, expected 3: ${line}`);
      const ground = await pollGround(pos, ["iron_helmet", "iron_sword", "iron_chestplate"]);
      for (const id of ["iron_helmet", "iron_sword", "iron_chestplate"]) {
        if (!ground.includes(id)) throw new Error(`drop missing ${id}: ${ground.slice(0, 240)}`);
      }
      const gone = await rcon(`data get entity ${state.wolfUuid} BukkitValues`);
      ctx.note(`after death BukkitValues: ${gone.slice(0, 180)}`);
      if (/pet_gear_/.test(gone)) {
        throw new Error(`BukkitValues still present: ${gone.slice(0, 220)}`);
      }
      if (!missingNbt(gone) && !/entity data/i.test(gone)) {
        throw new Error(`unexpected BukkitValues reply: ${gone.slice(0, 220)}`);
      }
      await rcon(`execute positioned ${fmt(pos)} run kill @e[type=minecraft:item,distance=..12]`);
      return `count=${count} drops=helmet+chest+sword bukkitValues gone`;
    }, 50_000);

    await ctx.step("horse family refused", async () => {
      const horseAt = {
        x: state.platform.standX + 1.3,
        y: state.platform.standY,
        z: state.platform.standZ,
      };
      await summonOwned("horse", horseAt, ",NoAI:1b");
      await ctx.sleep(500);
      const ownerRaw = await rcon(`data get entity ${HORSE} Owner`);
      if (!intsIn(ownerRaw, state.ownerInts)) {
        throw new Error(`horse owner ${ownerRaw}`);
      }
      await tp(bots.fugubot1, {
        x: state.platform.standX,
        y: state.platform.standY,
        z: state.platform.standZ,
      });
      const result = await refusalClick(bots.fugubot1, "horse", "馬系はペット装備・運搬の対象外です");
      if (result.title.includes("ペット装備")) {
        throw new Error(`horse opened the gear window: ${result.title}`);
      }
      if (result.window) {
        ctx.note(`horse window (not gear): ${result.title || "(untitled)"}`);
        try {
          bots.fugubot1.closeWindow(result.window);
        } catch (err) {
          ctx.note(`close horse window: ${err.message}`);
        }
      }
      if (!result.line.includes("馬系はペット装備・運搬の対象外です")) {
        throw new Error(`horse line: ${result.line}`);
      }
      return `line=${result.line} gearWindow=no`;
    }, 45_000);
  } finally {
    for (const bot of [bots.fugubot1, bots.fugubot2]) {
      if (!bot) continue;
      try {
        bot.setControlState("sneak", false);
      } catch (err) {
        ctx.note(`unsneak: ${err.message}`);
      }
      try {
        if (bot.currentWindow) bot.closeWindow(bot.currentWindow);
      } catch (err) {
        ctx.note(`close window: ${err.message}`);
      }
    }
    try {
      await rcon(`ride @e[type=minecraft:wolf,tag=${TAG},limit=1] dismount`);
    } catch (err) {
      ctx.note(`dismount: ${err.message}`);
    }
    try {
      await rcon(`kill @e[tag=${TAG}]`);
    } catch (err) {
      ctx.note(`kill tagged: ${err.message}`);
    }
    for (const pos of [state.wolfAt, state.platform && { x: state.platform.standX, y: state.platform.standY, z: state.platform.standZ }]) {
      if (!pos) continue;
      try {
        await rcon(`execute positioned ${fmt(pos)} run kill @e[type=minecraft:item,distance=..24]`);
      } catch (err) {
        ctx.note(`kill items: ${err.message}`);
      }
    }
    for (const name of ["fugubot1", "fugubot2"]) {
      try {
        await rcon(`effect clear ${name}`);
        await rcon(`clear ${name}`);
      } catch (err) {
        ctx.note(`clear ${name}: ${err.message}`);
      }
    }
    try {
      await removePlatform();
    } catch (err) {
      ctx.note(`platform cleanup: ${err.message}`);
    }
    if (state.difficultyChanged && state.difficulty) {
      try {
        const restored = await rcon(`difficulty ${state.difficulty}`);
        ctx.note(`difficulty restored: ${restored}`);
      } catch (err) {
        ctx.note(`difficulty restore failed: ${err.message}`);
        throw err;
      }
    }
  }

  async function waitCarried(want) {
    const started = Date.now();
    let last = "";
    while (Date.now() - started < 5_000) {
      // The whole Passengers compound collapses once the wolf has gear PDC, so the id is not in that dump.
      const id = await rcon("data get entity fugubot1 Passengers[0].id");
      const tags = await rcon("data get entity fugubot1 Passengers[0].Tags");
      last = `id=${id.slice(0, 100)} tags=${tags.slice(0, 100)}`;
      const riding = /minecraft:wolf/.test(id) || new RegExp(TAG).test(tags);
      if (riding === want) return last;
      await ctx.sleep(250);
    }
    throw new Error(`${want ? "wolf is not a passenger" : "wolf is still carried"}: ${last}`);
  }

  function parsePos(raw) {
    const match = String(raw).match(/\[([^\]]+)\]/);
    if (!match) return null;
    const nums = match[1].match(/-?\d+(?:\.\d+)?/g);
    if (!nums || nums.length < 3) return null;
    return { x: Number(nums[0]), y: Number(nums[1]), z: Number(nums[2]) };
  }
}
