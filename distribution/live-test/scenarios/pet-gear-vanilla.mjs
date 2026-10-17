import crypto from "node:crypto";

// B-088. Write-only in the implementation chat. Do not run here. Do not point this at production.
//
// 1. A sitting wolf wears an iron chestplate (armor 6, toughness 0) and an iron sword (tooltip 6).
//    Taken damage follows the vanilla formula, not the old percent table.
//    Dealt damage adds about 6, which is larger than the old half (3).
// 2. A parrot's weapon slot answers 武器を持てるのは狼・狐・猫だけです and does not save the weapon PDC.
// 3. /baltop chat has neither the treasury UUID ...0001 nor the market escrow UUID ...0002.
// 4. A second /baltop inside 10 seconds matches the first. Player chat stays 11 seconds apart per bot,
//    so the two bots speak one after the other.
//
// Hits use `damage ... minecraft:mob_attack`. The wolf's attack_damage is set to 0 because LevelledMobs
// otherwise adds its own scaled attack. Armor is not rendered on a wolf.

export const budgetMs = 10 * 60 * 1000;

const TAG = "fugu_petgear_vanilla";
const WOLF = `@e[type=minecraft:wolf,tag=${TAG},limit=1]`;
const PARROT = `@e[type=minecraft:parrot,tag=${TAG},limit=1]`;
const ZOMBIE = `@e[type=minecraft:zombie,tag=${TAG},limit=1]`;
const KEY_CHEST = "fuguplayerux:pet_gear_chest";
const KEY_WEAPON = "fuguplayerux:pet_gear_weapon";
const SWORD_BONUS = 6;
const TREASURY = "00000000-0000-0000-0000-000000000001";
const ESCROW = "00000000-0000-0000-0000-000000000002";
const SPECIES_REFUSAL = "武器を持てるのは狼・狐・猫だけです";
const HURT_GAP_MS = 1300;
const COMMAND_GAP_MS = 11_000;

function vanillaLeft(damage, armor, toughness) {
  const denom = 2 + toughness / 4;
  const points = Math.min(20, Math.max(armor / 5, armor - damage / denom));
  return round3(damage * (1 - points / 25));
}

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

function lastNumber(text) {
  const nums = String(text).match(/-?\d+(?:\.\d+)?/g);
  if (!nums) return null;
  return Number(nums[nums.length - 1]);
}

function assertNear(actual, expected, tolerance, label, raw) {
  if (actual == null || Number.isNaN(actual)) throw new Error(`${label} not numeric: ${raw}`);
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
    // keep the JSON form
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

function boardText(lines) {
  const kept = [];
  let header = false;
  for (const raw of lines) {
    const line = strip(raw).trim();
    if (!line) continue;
    if (line.includes("所持金トップ10")) header = true;
    if (
      line.includes("所持金トップ10")
      || line.includes("ふぐコイン")
      || line.includes("まだ誰の所持金もありません")
      || line.includes("ランキングの対象外")
      || line.includes("まだ記録されていません")
      || line.includes("読み取れませんでした")
      || line.includes("まだ使えません")
    ) {
      kept.push(line);
    }
  }
  return { header, text: kept.join("\n") };
}

export async function run(ctx) {
  const bots = {};
  const lastCommandAt = new Map();
  const state = {
    platform: null,
    difficulty: null,
    difficultyChanged: false,
    ownerUuid: "",
    ownerInts: [],
    wolfAt: null,
    wolfUuid: "",
    parrotAt: null,
    parrotUuid: "",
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
        if (bot.heldItem) throw new Error(`${bot.username} still holds ${bot.heldItem.name} on hotbar ${hot}`);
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
    throw new Error(`no ${kind} within 6 blocks of ${bot.username}`);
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
    throw new Error(`slot ${slot} is ${seen}, expected ${name}; top=${slotDump(liveWindow(bot, window), 0, 9)}`);
  }

  async function cursorPlace(bot, window, from, dest, name) {
    await click(bot, from, 0, 0);
    await ctx.sleep(200);
    await click(bot, dest, 0, 0);
    await ctx.sleep(300);
    await waitSlotName(bot, window, dest, name);
  }

  async function openGear(bot, kind, titleNeedle) {
    await closeWindow(bot);
    await emptyHand(bot);
    const hand = await serverHand(bot.username);
    if (hand) throw new Error(`${bot.username} SelectedItem before open: ${hand}`);
    const mob = await waitMob(bot, kind);
    bot.setControlState("sneak", true);
    await ctx.sleep(350);
    const pending = waitWindow(bot, 8_000);
    pending.catch(() => {});
    try {
      let winner = null;
      for (let attempt = 1; attempt <= 3 && !winner; attempt += 1) {
        await sneakUse(bot, mob);
        winner = await Promise.race([
          pending.then((window) => window).catch(() => null),
          ctx.sleep(1500).then(() => null),
        ]);
        if (!winner) ctx.note(`open ${kind} attempt ${attempt} got no window`);
      }
      if (!winner) winner = await pending;
      await ctx.sleep(300);
      const title = windowTitle(winner);
      if (!title.includes("ペット装備") || !title.includes(titleNeedle)) {
        throw new Error(`gear title: ${title}`);
      }
      return { window: winner, title, mob };
    } finally {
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
    await rcon(`data merge entity ${ZOMBIE} {Health:80f,Fire:0s}`);
    await ctx.sleep(200);
  }

  async function measureLoss(selector, amount, by, prepare) {
    const waitMs = (hurtAt.get(selector) || 0) + HURT_GAP_MS - Date.now();
    if (waitMs > 0) await ctx.sleep(waitMs);
    if (prepare) await prepare();
    const h0 = await readHealth(selector);
    if (h0.value < amount + 2) throw new Error(`health ${h0.value} too low for a ${amount} hit`);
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
    const immediate = samples.find((value) => h0.value - value > 0.05);
    const measured = immediate == null ? h1.value : immediate;
    const loss = round3(h0.value - measured);
    ctx.note(`hit amount=${amount}${by ? " by wolf" : ""} loss=${loss} samples=${samples.join(",")}`);
    if (measured <= 0) throw new Error(`entity died from ${amount}: ${reply}`);
    return { h0, loss, reply };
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
      [26000, 220, 26000],
      [26000, 180, 26000],
      [21000, 200, 21000],
    ];
    for (const [x, y, z] of spots) {
      await rcon(`tp ${bot.username} ${x} ${y} ${z}`);
      await ctx.sleep(400);
      const checks = [];
      for (const offset of ["~ ~-1 ~", "~ ~ ~", "~ ~1 ~", "~ ~2 ~"]) {
        checks.push(await rcon(`execute at ${bot.username} if block ${offset} minecraft:air`));
      }
      if (checks.every((line) => passed(line))) {
        state.platform = { x1: x - 4, y: y - 1, z1: z - 4, x2: x + 4, z2: z + 4, standX: x + 0.5, standY: y, standZ: z + 0.5 };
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
    if (/error|unknown|incorrect|failed|失敗/i.test(reply)) throw new Error(`summon ${kind}: ${reply}`);
    return reply;
  }

  async function playerBoard(bot) {
    const wait = (lastCommandAt.get(bot.username) || 0) + COMMAND_GAP_MS - Date.now();
    if (wait > 0) await ctx.sleep(wait);
    lastCommandAt.set(bot.username, Date.now());
    const seen = [];
    const onMsg = (message) => seen.push(strip(message));
    bot.on("messagestr", onMsg);
    bot.chat("/baltop");
    try {
      const deadline = Date.now() + 15_000;
      while (Date.now() < deadline) {
        const board = boardText(seen);
        if (board.header && (board.text.includes("ふぐコイン") || board.text.includes("まだ誰の所持金もありません") || board.text.includes("まだ記録されていません") || board.text.includes("読み取れません"))) {
          await ctx.sleep(400);
          return { finished: Date.now(), text: boardText(seen).text, lines: seen.slice() };
        }
        await ctx.sleep(200);
      }
      throw new Error(`${bot.username} /baltop: ${seen.join(" | ") || "(none)"}`);
    } finally {
      bot.removeListener("messagestr", onMsg);
    }
  }

  try {
    await ctx.step("plugin up", async () => {
      const line = await ctx.log.waitFor(/FuguPlayerUx enabled/, 30_000);
      return line.match(/FuguPlayerUx enabled[^\r\n]*/)?.[0] || line;
    }, 40_000);

    await ctx.step("platform and sitting wolf", async () => {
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
      state.ownerInts = uuidToInts(state.ownerUuid);
      state.wolfAt = { x: state.platform.standX + 1.3, y: state.platform.standY, z: state.platform.standZ };
      await summonOwned("wolf", state.wolfAt, `,NoAI:1b,Sitting:1b,CustomName:{text:"オオカミ"},CustomNameVisible:0b`);
      await ctx.sleep(600);
      const ownerRaw = await rcon(`data get entity ${WOLF} Owner`);
      if (!intsIn(ownerRaw, state.ownerInts)) throw new Error(`owner ${ownerRaw}`);
      let sitting = await rcon(`data get entity ${WOLF} Sitting`);
      if (!/1b|\btrue\b/i.test(sitting)) {
        await rcon(`data merge entity ${WOLF} {Sitting:1b}`);
        sitting = await rcon(`data get entity ${WOLF} Sitting`);
      }
      if (!/1b|\btrue\b/i.test(sitting)) throw new Error(`wolf not sitting: ${sitting}`);
      await tryAttribute(WOLF, [
        ["minecraft:max_health", 20],
        ["minecraft:generic.max_health", 20],
      ]);
      await rcon(`data merge entity ${WOLF} {Health:20f}`);
      const health = await readHealth(WOLF);
      if (health.value < 16) throw new Error(`wolf health ${health.value}`);
      state.wolfUuid = intsToUuid(await rcon(`data get entity ${WOLF} UUID`));
      if (!state.wolfUuid) throw new Error("wolf uuid missing");
      await tryAttribute(WOLF, [
        ["minecraft:attack_damage", 0],
        ["minecraft:generic.attack_damage", 0],
      ]);
      await tp(bots.fugubot2, { x: state.platform.standX + 3, y: state.platform.standY, z: state.platform.standZ + 3 });
      return `spot=${spot} health=${health.value}`;
    }, 180_000);

    await ctx.step("iron chest uses vanilla armor", async () => {
      await clearBot(bots.fugubot1);
      await tp(bots.fugubot1, { x: state.platform.standX, y: state.platform.standY, z: state.platform.standZ });
      const before = await readHealth(WOLF);
      const amount = before.value >= 18 ? 10 : Math.max(4, Math.floor(before.value * 0.45));
      const plain = await measureLoss(WOLF, amount, "", prepareWolf);
      if (!(plain.loss >= 1)) throw new Error(`unarmored hit did nothing: ${plain.reply}`);
      await give(bots.fugubot1, "minecraft:iron_chestplate", 1);
      const opened = await openGear(bots.fugubot1, "wolf", "オオカミ");
      const from = slotOf(liveWindow(bots.fugubot1, opened.window), "iron_chestplate", 9);
      if (from < 9) throw new Error(`chestplate not in inventory: ${slotDump(opened.window, 0, 45)}`);
      await cursorPlace(bots.fugubot1, opened.window, from, 1, "iron_chestplate");
      await closeWindow(bots.fugubot1);
      await ctx.sleep(300);
      const worn = await pdcHas(state.wolfUuid, KEY_CHEST);
      if (!worn.ok) throw new Error(`chest not saved: ${worn.raw}`);
      const armored = await measureLoss(WOLF, amount, "", prepareWolf);
      const expected = vanillaLeft(plain.loss, 6, 0);
      assertNear(armored.loss, expected, Math.max(0.15, plain.loss * 0.025), "iron chestplate", `plain=${plain.loss}`);
      return `amount=${amount} plain=${plain.loss} armored=${armored.loss} expected=${expected} (armor 6 toughness 0)`;
    }, 90_000);

    await ctx.step("iron sword adds the full tooltip", async () => {
      if (state.difficulty === "peaceful") {
        await rcon("difficulty easy");
        state.difficultyChanged = true;
      }
      const zombieAt = { x: state.wolfAt.x + 20, y: state.wolfAt.y + 2, z: state.wolfAt.z };
      const zx = Math.floor(zombieAt.x);
      const zy = Math.floor(zombieAt.y);
      const zz = Math.floor(zombieAt.z);
      await rcon(`fill ${zx - 1} ${zy} ${zz - 1} ${zx + 1} ${zy + 2} ${zz + 1} minecraft:air`);
      await rcon(`setblock ${zx} ${zy - 1} ${zz} minecraft:stone`);
      const summoned = await rcon(
        `summon minecraft:zombie ${fmt(zombieAt)} {Tags:["${TAG}","boss"],NoAI:1b,NoGravity:1b,PersistenceRequired:1b,CanPickUpLoot:0b,Health:80f,Fire:0s}`
      );
      if (/error|unknown|incorrect|failed|失敗/i.test(summoned)) throw new Error(`summon zombie: ${summoned}`);
      await tryAttribute(ZOMBIE, [
        ["minecraft:max_health", 80],
        ["minecraft:generic.max_health", 80],
      ]);
      await tryAttribute(ZOMBIE, [
        ["minecraft:armor", 0],
        ["minecraft:generic.armor", 0],
      ]);
      await give(bots.fugubot1, "minecraft:iron_sword", 1);
      const opened = await openGear(bots.fugubot1, "wolf", "オオカミ");
      const from = slotOf(liveWindow(bots.fugubot1, opened.window), "iron_sword", 9);
      if (from < 9) throw new Error(`sword not in inventory: ${slotDump(opened.window, 0, 45)}`);
      const plain = await (async () => {
        await closeWindow(bots.fugubot1);
        await tryAttribute(WOLF, [
          ["minecraft:attack_damage", 0],
          ["minecraft:generic.attack_damage", 0],
        ]);
        return measureLoss(ZOMBIE, 4, WOLF, prepareZombie);
      })();
      if (!(plain.loss >= 1)) throw new Error(`unarmed wolf hit did nothing: ${plain.reply}`);
      await tryAttribute(WOLF, [
        ["minecraft:attack_damage", 0],
        ["minecraft:generic.attack_damage", 0],
      ]);
      const again = await openGear(bots.fugubot1, "wolf", "オオカミ");
      const swordFrom = slotOf(liveWindow(bots.fugubot1, again.window), "iron_sword", 9);
      if (swordFrom < 9) throw new Error("sword left the inventory before it was stored");
      await cursorPlace(bots.fugubot1, again.window, swordFrom, 3, "iron_sword");
      await closeWindow(bots.fugubot1);
      await ctx.sleep(300);
      const saved = await pdcHas(state.wolfUuid, KEY_WEAPON);
      if (!saved.ok) throw new Error(`sword not saved: ${saved.raw}`);
      const boosted = await measureLoss(ZOMBIE, 4, WOLF, prepareZombie);
      const bonus = round3(boosted.loss - plain.loss);
      if (!(bonus > 4)) throw new Error(`sword bonus ${bonus} is not larger than the old half of 6`);
      assertNear(boosted.loss, plain.loss + SWORD_BONUS, 0.6, "iron sword bonus", `plain=${plain.loss}`);
      await rcon(`kill ${ZOMBIE}`);
      return `plain=${plain.loss} withSword=${boosted.loss} bonus=${bonus}`;
    }, 90_000);

    await ctx.step("parrot cannot hold a weapon", async () => {
      state.parrotAt = { x: state.platform.standX - 1.4, y: state.platform.standY, z: state.platform.standZ };
      await summonOwned("parrot", state.parrotAt, `,NoAI:1b,Sitting:1b,CustomName:{text:"オウム"},CustomNameVisible:0b`);
      await ctx.sleep(600);
      state.parrotUuid = intsToUuid(await rcon(`data get entity ${PARROT} UUID`));
      if (!state.parrotUuid) throw new Error("parrot uuid missing");
      await clearBot(bots.fugubot1);
      await give(bots.fugubot1, "minecraft:iron_sword", 1);
      await tp(bots.fugubot1, { x: state.platform.standX, y: state.platform.standY, z: state.platform.standZ });
      const opened = await openGear(bots.fugubot1, "parrot", "オウム");
      await waitSlotName(bots.fugubot1, opened.window, 3, "gray_stained_glass_pane");
      const window = liveWindow(bots.fugubot1, opened.window);
      const from = slotOf(window, "iron_sword", 9);
      if (from < 9) throw new Error(`sword not in parrot window: ${slotDump(window, 0, 45)}`);
      const seen = [];
      const onMsg = (message) => seen.push(strip(message));
      bots.fugubot1.on("messagestr", onMsg);
      try {
        await click(bots.fugubot1, from, 0, 1);
        const deadline = Date.now() + 6_000;
        while (Date.now() < deadline && !seen.some((line) => line.includes(SPECIES_REFUSAL))) await ctx.sleep(150);
      } finally {
        bots.fugubot1.removeListener("messagestr", onMsg);
      }
      if (!seen.some((line) => line.includes(SPECIES_REFUSAL))) {
        throw new Error(`parrot refusal missing: ${seen.join(" | ") || "(none)"}`);
      }
      await waitSlotName(bots.fugubot1, opened.window, 3, "gray_stained_glass_pane");
      if (countItem(bots.fugubot1, "iron_sword") < 1) throw new Error("sword left the inventory");
      await closeWindow(bots.fugubot1);
      const saved = await pdcHas(state.parrotUuid, KEY_WEAPON);
      if (saved.ok) throw new Error(`parrot saved a weapon: ${saved.raw}`);
      return SPECIES_REFUSAL;
    }, 70_000);

    await ctx.step("baltop hides escrow and repeats inside 10s", async () => {
      const first = await playerBoard(bots.fugubot1);
      const secondStarted = Date.now();
      const second = await playerBoard(bots.fugubot2);
      const gap = secondStarted - first.finished;
      if (gap < 0 || gap > 9_500) throw new Error(`baltop gap ${gap}ms is outside the 10s cache window`);
      for (const board of [first, second]) {
        if (board.text.includes(TREASURY)) throw new Error(`treasury leaked: ${board.text.slice(0, 300)}`);
        if (board.text.includes(ESCROW)) throw new Error(`escrow leaked: ${board.text.slice(0, 300)}`);
      }
      if (first.text !== second.text) {
        throw new Error(`cache mismatch\n1: ${first.text}\n2: ${second.text}`);
      }
      return `gap=${gap}ms lines=${first.text.split("\n").length}`;
    }, 40_000);

    return "pet gear vanilla";
  } finally {
    try {
      if (bots.fugubot1) await closeWindow(bots.fugubot1);
    } catch (err) {
      ctx.note(`cleanup window: ${err.message}`);
    }
    try {
      await rcon(`kill @e[tag=${TAG}]`);
    } catch (err) {
      ctx.note(`cleanup mobs: ${err.message}`);
    }
    try {
      await removePlatform();
    } catch (err) {
      ctx.note(`cleanup platform: ${err.message}`);
    }
    if (state.difficultyChanged && state.difficulty) {
      try {
        await rcon(`difficulty ${state.difficulty}`);
      } catch (err) {
        ctx.note(`restore difficulty: ${err.message}`);
      }
    }
  }
}
