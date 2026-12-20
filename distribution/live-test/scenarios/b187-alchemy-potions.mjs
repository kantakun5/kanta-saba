// B-187/B-199: Romance Potions (10 new kinds), Feather Step water restore, Decoy cleanup,
// 2x2 Dedicated 3D Forbidden Alchemy Furnace (HTTP pack, BARRIER/floor protection, 8-cap, Lyla 5,000C & sell refusal,
// Vanilla + Fugu + zero-loss refund + 2-click pickup + legacy/B-185 isolation).
// Bot: fugubot1 only (survival). Player chat commands stay >= 11s apart.

import { spawnSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";

export const budgetMs = 10 * 60 * 1000;

const COMMAND_GAP_MS = 11_000;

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
    throw new Error(`${label} ${actual} expected ${expected} ± ${tolerance} (raw=${raw})`);
  }
}

function passed(reply) {
  const raw = strip(reply);
  return /passed|成功/i.test(raw) && !/failed|失敗/i.test(raw);
}

function parseEntityCount(raw) {
  const text = strip(raw);
  if (/failed|失敗|No entity/i.test(text)) return 0;
  const match = text.match(/count:\s*(\d+)|(\d+)/i);
  if (!match) return passed(text) ? 1 : 0;
  return Number(match[1] ?? match[2]);
}

function countItem(bot, name) {
  return bot.inventory
    .items()
    .filter((item) => item && item.name === name)
    .reduce((sum, item) => sum + item.count, 0);
}

function vec(bot, x, y, z) {
  const Sample = bot.entity.position.constructor;
  return new Sample(x, y, z);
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
  if (Array.isArray(item.lore)) parts.push(item.lore.map(textOf).join(" "));
  if (Array.isArray(item.customLore)) parts.push(item.customLore.map(textOf).join(" "));
  return strip(parts.join(" "));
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

function findBottomSlot(win, name) {
  const slots = win.slots || [];
  const bottomStart = Number.isFinite(win.inventoryStart)
    ? win.inventoryStart
    : Math.max(0, slots.length - 36);
  for (let i = bottomStart; i < slots.length; i += 1) {
    if (slots[i] && slots[i].name === name) return i;
  }
  return -1;
}

function parseBalance(text) {
  const match = strip(text).match(/残高=([0-9,]+(?:\.[0-9]+)?)/);
  if (!match) throw new Error(`no balance in: ${strip(text)}`);
  return Number(match[1].replaceAll(",", ""));
}

function resolveUnifiedPackPort(mcPortRaw, logText) {
  const mcPort = Number(mcPortRaw);
  const defaultPort = mcPort === 1123 ? 8165 : mcPort === 1124 ? 8265 : mcPort === 1125 ? 8365 : 8165;
  if (logText) {
    const matches = [...String(logText).matchAll(/unified resource pack hosted on port (\d+)/g)];
    if (matches.length > 0) {
      return Number(matches[matches.length - 1][1]);
    }
  }
  const logPath = process.env.FUGU_LOG;
  if (logPath && fs.existsSync(logPath)) {
    try {
      const txt = fs.readFileSync(logPath, "utf8");
      const matches = [...txt.matchAll(/unified resource pack hosted on port (\d+)/g)];
      if (matches.length > 0) {
        return Number(matches[matches.length - 1][1]);
      }
    } catch {
      // fall back to default mapping
    }
  }
  return defaultPort;
}

function resolvePotionsPackPort(mcPortRaw, logText) {
  const mcPort = Number(mcPortRaw);
  const defaultPort = mcPort === 1123 ? 8169 : mcPort === 1124 ? 8269 : mcPort === 1125 ? 8369 : 8169;
  if (logText) {
    const matches = [...String(logText).matchAll(/potions resource pack hosted on port (\d+)/g)];
    if (matches.length > 0) {
      return Number(matches[matches.length - 1][1]);
    }
  }
  const logPath = process.env.FUGU_LOG;
  if (logPath && fs.existsSync(logPath)) {
    try {
      const txt = fs.readFileSync(logPath, "utf8");
      const matches = [...txt.matchAll(/potions resource pack hosted on port (\d+)/g)];
      if (matches.length > 0) {
        return Number(matches[matches.length - 1][1]);
      }
    } catch {
      // fall back to default mapping
    }
  }
  return defaultPort;
}

function verifyZipEntries(zipBuf, requiredEntries) {
  const tmpZip = path.join(os.tmpdir(), `fugu-b199-rp-${process.pid}-${Date.now()}.zip`);
  const pyScript = [
    "import zipfile, json, sys",
    "zpath, req = sys.argv[1], json.loads(sys.argv[2])",
    "with zipfile.ZipFile(zpath, 'r') as zf:",
    "    names = set(zf.namelist())",
    "missing = [r for r in req if r not in names]",
    "print(json.dumps({'count': len(names), 'missing': missing}))",
    "",
  ].join("\n");
  const py = path.join(os.tmpdir(), `fugu-b199-zip-${process.pid}.py`);
  fs.writeFileSync(tmpZip, zipBuf);
  fs.writeFileSync(py, pyScript, "utf8");
  try {
    const res = spawnSync("python", [py, tmpZip, JSON.stringify(requiredEntries)], {
      encoding: "utf8",
      windowsHide: true,
    });
    if (res.status !== 0) {
      throw new Error(`zip check failed: ${(res.stderr || res.stdout || "").trim().slice(0, 400)}`);
    }
    const parsed = JSON.parse(res.stdout || "{}");
    if (!Array.isArray(parsed.missing) || parsed.missing.length > 0) {
      throw new Error(`resource pack missing entries: ${JSON.stringify(parsed.missing)}`);
    }
    return parsed.count;
  } finally {
    try {
      fs.unlinkSync(tmpZip);
    } catch {}
    try {
      fs.unlinkSync(py);
    } catch {}
  }
}

export async function run(ctx) {
  const logStart = ctx.log.length();
  let bot = null;
  let platform = null;
  let placeSeq = 1;
  let digSeq = 1;
  let lastCommandAt = 0;
  const chatHistory = [];

  async function rcon(command) {
    return strip(await ctx.rcon.command(command));
  }

  async function attr(name, target = "fugubot1") {
    const raw = await rcon(`attribute ${target} ${name} get`);
    const value = lastNumber(raw);
    if (value == null) {
      throw new Error(`attribute ${name} returned non-numeric response: ${raw}`);
    }
    return { raw, value };
  }

  async function until(label, fn, timeoutMs = 8_000, intervalMs = 150) {
    const started = Date.now();
    let lastErr = null;
    while (Date.now() - started < timeoutMs) {
      try {
        const res = await fn();
        if (res) return res;
      } catch (err) {
        lastErr = err;
      }
      await ctx.sleep(intervalMs);
    }
    throw new Error(`timeout waiting for ${label}${lastErr ? `: ${lastErr.message}` : ""}`);
  }

  async function waitItem(targetBot, name, timeoutMs = 6_000) {
    return until(
      `item ${name} in ${targetBot.username} inventory`,
      () => targetBot.inventory.items().find((it) => it && it.name === name) || null,
      timeoutMs,
      100
    );
  }

  async function equipHotbar(targetBot, name) {
    const item = await waitItem(targetBot, name);
    if (item.slot >= 36 && item.slot <= 44) {
      targetBot.setQuickBarSlot(item.slot - 36);
    } else {
      await targetBot.equip(item, "hand");
    }
    await until(
      `server SelectedItem ${name}`,
      async () => {
        const held = await rcon(`data get entity ${targetBot.username} SelectedItem.id`);
        return held.includes(`minecraft:${name}`)
          ? targetBot.inventory.items().find((it) => it && it.name === name) || item
          : null;
      },
      5_000,
      150
    );
    return targetBot.inventory.items().find((it) => it && it.name === name) || item;
  }

  async function waitBlock(targetBot, x, y, z, expectedName, timeoutMs = 8_000) {
    return until(
      `client block ${expectedName} at ${x},${y},${z}`,
      () => {
        const b = targetBot.blockAt(vec(targetBot, x, y, z));
        return b && b.name === expectedName ? b : null;
      },
      timeoutMs,
      150
    );
  }

  async function playerCommand(targetBot, command, matcher, timeoutMs = 15_000) {
    const wait = lastCommandAt + COMMAND_GAP_MS - Date.now();
    if (wait > 0) await ctx.sleep(wait);
    const startIdx = chatHistory.length;
    const promise = matcher
      ? ctx.bots.waitMessage(targetBot, (msg) => matcher(strip(msg)), timeoutMs)
      : null;
    lastCommandAt = Date.now();
    targetBot.chat(command);
    const matched = promise ? strip(await promise) : "";
    await ctx.sleep(300);
    return { matched, recent: chatHistory.slice(startIdx) };
  }

  async function drink(targetBot, kind, needle, options = {}) {
    await rcon(`clear ${targetBot.username}`);
    if (!options.keep) {
      await rcon(`fugupotion clear ${targetBot.username}`);
    }
    const gave = await rcon(`fugupotion give ${targetBot.username} ${kind} 1`);
    const item = await equipHotbar(targetBot, "potion");
    const heard = ctx.bots.waitMessage(
      targetBot,
      (text) => strip(text).includes(needle),
      12_000
    );
    if (!targetBot.heldItem || targetBot.heldItem.name !== "potion") {
      await targetBot.equip(item, "hand");
    }
    await targetBot.consume();
    const line = strip(await heard);
    await ctx.sleep(250);
    return { line, gave };
  }

  async function rightClickBlock(targetBot, x, y, z, cursorY = 0.8) {
    const target = vec(targetBot, x, y, z);
    await targetBot.lookAt(target.offset(0.5, cursorY, 0.5), true);
    await ctx.sleep(250);
    placeSeq += 1;
    targetBot._client.write("block_place", {
      hand: "main_hand",
      location: target,
      direction: 1,
      cursorX: 0.5,
      cursorY,
      cursorZ: 0.5,
      insideBlock: false,
      worldBorderHit: false,
      sequence: placeSeq,
    });
  }

  async function dropHeldOrToss(targetBot, itemName) {
    const item = await equipHotbar(targetBot, itemName);
    await ctx.sleep(200);
    try {
      await targetBot.toss(item.type, null, 1);
    } catch (err) {
      ctx.note(`toss ${itemName} fallback to Q-drop: ${err.message}`);
    }
    await ctx.sleep(400);
    if (countItem(targetBot, itemName) > 0) {
      await equipHotbar(targetBot, itemName);
      digSeq += 1;
      targetBot._client.write("block_dig", {
        status: 4,
        location: { x: 0, y: 0, z: 0 },
        face: 0,
        sequence: digSeq,
      });
      await until(`drop consumed ${itemName}`, () => countItem(targetBot, itemName) === 0, 4_000, 100);
    }
  }

  const ALCHEMY_FX_NBT_SELECTOR = ',nbt={BukkitValues:{"fugu_potions:cauldron_fx":1b}}';

  async function countBoxEntities(type, x, y, z, dx = 3, dy = 4, dz = 3, extraSelector = "") {
    const raw = await rcon(
      `execute if entity @e[type=minecraft:${type},x=${x},y=${y},z=${z},dx=${dx},dy=${dy},dz=${dz}${extraSelector}]`
    );
    return parseEntityCount(raw);
  }

  async function countDisplaysNear(x, y, z, extraSelector = "") {
    const items = await countBoxEntities("item_display", x - 1, y - 1, z - 1, 3, 4, 3, extraSelector);
    const texts = await countBoxEntities("text_display", x - 1, y - 1, z - 1, 3, 4, 3, extraSelector);
    return { items, texts, total: items + texts };
  }

  async function countAlchemyDisplaysNear(x, y, z) {
    return countDisplaysNear(x, y, z, ALCHEMY_FX_NBT_SELECTOR);
  }

  async function countFurnaceEntities(x, y, z) {
    const items = await countBoxEntities("item_display", x - 1, y - 1, z - 1, 4, 4, 4);
    const texts = await countBoxEntities("text_display", x - 1, y - 1, z - 1, 4, 4, 4);
    const inters = await countBoxEntities("interaction", x - 1, y - 1, z - 1, 4, 4, 4);
    return { items, texts, inters, total: items + texts + inters };
  }

  function findFurnaceInteraction(targetBot, x, y, z) {
    return (
      Object.values(targetBot.entities).find(
        (e) =>
          e &&
          e.name === "interaction" &&
          Math.abs(e.position.x - (x + 1)) <= 2.5 &&
          Math.abs(e.position.y - y) <= 2.5 &&
          Math.abs(e.position.z - (z + 1)) <= 2.5
      ) || null
    );
  }

  async function rightClickFurnace(targetBot, x, y, z) {
    const inter = findFurnaceInteraction(targetBot, x, y, z);
    const aim = vec(targetBot, x + 1.0, y + 0.8, z + 1.0);
    await targetBot.lookAt(aim, true).catch(() => {});
    await ctx.sleep(200);
    if (inter) {
      targetBot._client.write("use_entity", {
        target: inter.id,
        hand: "main_hand",
        location: { x: 0, y: 0.6, z: 0 },
        sneaking: false,
      });
      return true;
    }
    await rightClickBlock(targetBot, x, y, z, 0.8);
    return false;
  }

  async function shiftLeftClickFurnace(targetBot, x, y, z, forceBlockDig = false) {
    const inter = findFurnaceInteraction(targetBot, x, y, z);
    const aim = vec(targetBot, x + 1.0, y + 0.8, z + 1.0);
    await targetBot.lookAt(aim, true).catch(() => {});
    const prevPhysics = targetBot.physicsEnabled;
    targetBot.physicsEnabled = true;
    targetBot.setControlState("sneak", true);
    await ctx.sleep(350);
    try {
      if (inter && !forceBlockDig) {
        targetBot._client.write("attack", { entityId: inter.id });
      } else {
        digSeq += 1;
        targetBot._client.write("block_dig", {
          status: 0,
          location: { x, y, z },
          face: 1,
          sequence: digSeq,
        });
      }
      await ctx.sleep(250);
    } finally {
      targetBot.setControlState("sneak", false);
      targetBot.physicsEnabled = prevPhysics;
    }
  }

  async function placePlatform(targetBot) {
    const spots = [
      [25000, 220, 25000],
      [25000, 180, 25000],
      [25000, 140, 25000],
      [20000, 200, 20000],
    ];
    for (const [x, y, z] of spots) {
      await rcon(`tp ${targetBot.username} ${x} ${y} ${z}`);
      await ctx.sleep(400);
      const below = await rcon(`execute at ${targetBot.username} if block ~ ~-1 ~ minecraft:air`);
      const feet = await rcon(`execute at ${targetBot.username} if block ~ ~ ~ minecraft:air`);
      const head = await rcon(`execute at ${targetBot.username} if block ~ ~1 ~ minecraft:air`);
      const above = await rcon(`execute at ${targetBot.username} if block ~ ~2 ~ minecraft:air`);
      ctx.note(`spot ${x} ${y} ${z}: ${below} | ${feet} | ${head} | ${above}`);
      if ([below, feet, head, above].every((line) => passed(line))) {
        platform = {
          cx: x,
          cy: y,
          cz: z,
          x1: x - 9,
          y: y - 1,
          z1: z - 9,
          x2: x + 9,
          z2: z + 9,
          standX: x + 0.5,
          standY: y,
          standZ: z + 0.5,
        };
        await rcon(
          `fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:stone`
        );
        await rcon(`tp ${targetBot.username} ${platform.standX} ${platform.standY} ${platform.standZ}`);
        await waitBlock(targetBot, x, platform.y, z, "stone");
        await ctx.sleep(400);
        return `${platform.standX} ${platform.standY} ${platform.standZ}`;
      }
    }
    throw new Error("no clear spot for the B-187 potion/alchemy platform");
  }

  async function cleanupPlatformArea() {
    if (!platform) return;
    const dx = platform.x2 - platform.x1 + 2;
    const dz = platform.z2 - platform.z1 + 2;
    for (const ent of ["item", "item_display", "text_display", "interaction", "armor_stand"]) {
      await rcon(
        `kill @e[type=minecraft:${ent},x=${platform.x1 - 1},y=${platform.y - 2},z=${platform.z1 - 1},dx=${dx},dy=8,dz=${dz}]`
      ).catch(() => {});
    }
    await rcon(
      `fill ${platform.x1} ${platform.y - 2} ${platform.z1} ${platform.x2} ${platform.y + 4} ${platform.z2} minecraft:air`
    );
    platform = null;
  }

  try {
    await ctx.step(
      "plugins up",
      async () => {
        const line = await ctx.log.waitFor(/FuguPotions enabled mixes=13 kinds=23/, 30_000);
        return line;
      },
      40_000
    );

    await ctx.step(
      "FuguPotions3D.zip HTTP delivery & manifest",
      async () => {
        let rpPort = resolveUnifiedPackPort(process.env.FUGU_MC_PORT, ctx.log.textSince(0));
        let rpUrl = `http://127.0.0.1:${rpPort}/FuguUnifiedPack.zip`;
        let resp = null;
        try {
          resp = await fetch(rpUrl);
        } catch {
          resp = null;
        }
        if (!resp || resp.status !== 200) {
          rpPort = resolvePotionsPackPort(process.env.FUGU_MC_PORT, ctx.log.textSince(0));
          rpUrl = `http://127.0.0.1:${rpPort}/FuguPotions3D.zip`;
          resp = await fetch(rpUrl);
        }
        if (resp.status !== 200) {
          throw new Error(`potions resource pack HTTP ${resp.status} from ${rpUrl}`);
        }
        const zipBuf = Buffer.from(await resp.arrayBuffer());
        if (zipBuf.length <= 10_000) {
          throw new Error(`FuguPotions3D.zip unexpectedly small (${zipBuf.length} bytes)`);
        }
        if (zipBuf[0] !== 0x50 || zipBuf[1] !== 0x4b) {
          throw new Error(`FuguPotions3D.zip invalid PK header: ${zipBuf.subarray(0, 4).toString("hex")}`);
        }
        const entryCount = verifyZipEntries(zipBuf, [
          "pack.mcmeta",
          "assets/fugu_potions/items/alchemy_furnace_body.json",
        ]);
        return `HTTP 200 (${zipBuf.length}B, PK ok, ${entryCount} entries, port=${rpPort})`;
      },
      30_000
    );

    await ctx.step(
      "join bot & platform",
      async () => {
        bot = await ctx.bots.join("fugubot1", 90_000);
        bot.on("messagestr", (msg) => {
          chatHistory.push(strip(msg));
        });
        bot.physicsEnabled = false;
        await rcon("gamemode survival fugubot1");
        await rcon("effect clear fugubot1");
        await rcon("fugupotion clear fugubot1");
        await rcon("clear fugubot1");
        await rcon("effect give fugubot1 minecraft:resistance 1000000 1 true");
        await rcon("effect give fugubot1 minecraft:slow_falling 1000000 0 true");
        const spot = await placePlatform(bot);
        return `fugubot1 survival at ${spot}`;
      },
      120_000
    );

    await ctx.step(
      "new potions attributes & zero leak",
      async () => {
        const base = {
          blockReach: await attr("minecraft:block_interaction_range"),
          entityReach: await attr("minecraft:entity_interaction_range"),
          jump: await attr("minecraft:jump_strength"),
          safeFall: await attr("minecraft:safe_fall_distance"),
          speed: await attr("minecraft:movement_speed"),
          step: await attr("minecraft:step_height"),
          luck: await attr("minecraft:luck"),
          gravity: await attr("minecraft:gravity"),
          scale: await attr("minecraft:scale"),
        };

        // 1) titan_reach: block_interaction_range +2.5, entity_interaction_range unchanged
        await drink(bot, "titan_reach", "巨人の手になった");
        const trBlock = await attr("minecraft:block_interaction_range");
        const trEntity = await attr("minecraft:entity_interaction_range");
        assertNear(trBlock.value, base.blockReach.value + 2.5, 0.01, "titan_reach block_interaction_range", trBlock.raw);
        assertNear(trEntity.value, base.entityReach.value, 0.001, "titan_reach entity_interaction_range unchanged", trEntity.raw);

        // 2) moon_leap: jump_strength +0.26, safe_fall_distance +12
        await drink(bot, "moon_leap", "月面跳躍になった", { keep: true });
        const mlJump = await attr("minecraft:jump_strength");
        const mlFall = await attr("minecraft:safe_fall_distance");
        assertNear(mlJump.value, base.jump.value + 0.26, 0.005, "moon_leap jump_strength", mlJump.raw);
        assertNear(mlFall.value, base.safeFall.value + 12.0, 0.05, "moon_leap safe_fall_distance", mlFall.raw);

        // 3) dash_wind: movement_speed +25% (ADD_SCALAR 0.25), step_height -> 1.0 (base 0.6 + 0.4)
        await drink(bot, "dash_wind", "疾風ダッシュになった", { keep: true });
        const dwSpeed = await attr("minecraft:movement_speed");
        const dwStep = await attr("minecraft:step_height");
        assertNear(dwSpeed.value, base.speed.value * 1.25, 0.002, "dash_wind movement_speed", dwSpeed.raw);
        assertNear(dwStep.value, base.step.value + 0.4, 0.01, "dash_wind step_height", dwStep.raw);
        assertNear(dwStep.value, 1.0, 0.02, "dash_wind step_height=1.0", dwStep.raw);

        // 4) rainbow_aura: luck +1.0
        await drink(bot, "rainbow_aura", "虹色オーラをまとった", { keep: true });
        const raLuck = await attr("minecraft:luck");
        assertNear(raLuck.value, base.luck.value + 1.0, 0.01, "rainbow_aura luck", raLuck.raw);

        // Clear via /fugupotion clear -> 100% restore
        await rcon("fugupotion clear fugubot1");
        await ctx.sleep(300);
        for (const [label, key, baseline] of [
          ["block_interaction_range", "minecraft:block_interaction_range", base.blockReach],
          ["entity_interaction_range", "minecraft:entity_interaction_range", base.entityReach],
          ["jump_strength", "minecraft:jump_strength", base.jump],
          ["safe_fall_distance", "minecraft:safe_fall_distance", base.safeFall],
          ["movement_speed", "minecraft:movement_speed", base.speed],
          ["step_height", "minecraft:step_height", base.step],
          ["luck", "minecraft:luck", base.luck],
        ]) {
          const now = await attr(key);
          assertNear(now.value, baseline.value, 0.005, `${label} after fugupotion clear`, now.raw);
        }

        // 5) mystery_brew: triggers 2 random effects in chat, then milk restores 100%
        await rcon("clear fugubot1");
        await rcon("fugupotion give fugubot1 mystery_brew 1");
        const mysteryPotion = await equipHotbar(bot, "potion");
        const mysteryTriggerP = ctx.bots.waitMessage(
          bot,
          (text) => /禁断の闇鍋発動：.+ ＋ .+/.test(strip(text)),
          12_000
        );
        if (!bot.heldItem || bot.heldItem.name !== "potion") {
          await bot.equip(mysteryPotion, "hand");
        }
        await bot.consume();
        const mysteryLine = strip(await mysteryTriggerP);
        ctx.note(`mystery_brew: ${mysteryLine}`);

        await rcon("clear fugubot1");
        const milkP = ctx.bots.waitMessage(bot, (text) => strip(text).includes("牛乳で解除："), 12_000);
        await rcon("item replace entity fugubot1 hotbar.0 with minecraft:milk_bucket");
        const milk = await equipHotbar(bot, "milk_bucket");
        if (!bot.heldItem || bot.heldItem.name !== "milk_bucket") {
          await bot.equip(milk, "hand");
        }
        await bot.consume();
        const milkLine = strip(await milkP);
        ctx.note(`milk clear: ${milkLine}`);
        await ctx.sleep(350);

        for (const [label, key, baseline] of [
          ["block_interaction_range", "minecraft:block_interaction_range", base.blockReach],
          ["entity_interaction_range", "minecraft:entity_interaction_range", base.entityReach],
          ["jump_strength", "minecraft:jump_strength", base.jump],
          ["safe_fall_distance", "minecraft:safe_fall_distance", base.safeFall],
          ["movement_speed", "minecraft:movement_speed", base.speed],
          ["step_height", "minecraft:step_height", base.step],
          ["luck", "minecraft:luck", base.luck],
          ["gravity", "minecraft:gravity", base.gravity],
          ["scale", "minecraft:scale", base.scale],
        ]) {
          const now = await attr(key);
          assertNear(now.value, baseline.value, 0.005, `${label} after milk`, now.raw);
        }

        await rcon("effect clear fugubot1");
        await rcon("effect give fugubot1 minecraft:resistance 1000000 1 true");
        await rcon("effect give fugubot1 minecraft:slow_falling 1000000 0 true");
        return `reach=${trBlock.value}(entity=${trEntity.value}) jump=${mlJump.value} fall=${mlFall.value} speed=${dwSpeed.value.toFixed(4)} step=${dwStep.value} luck=${raLuck.value} | ${mysteryLine}`;
      },
      120_000
    );

    await ctx.step(
      "feather_step water restore & decoy cleanup",
      async () => {
        // Build 3x3 pure water source pool at x = cx+4..cx+6, z = cz-1..cz+1, y = platform.y
        const px0 = platform.cx + 4;
        const pz0 = platform.cz - 1;
        const py = platform.y;
        await rcon(`fill ${px0 - 1} ${py - 1} ${pz0 - 1} ${px0 + 3} ${py - 1} ${pz0 + 3} minecraft:stone`);
        await rcon(`fill ${px0 - 1} ${py} ${pz0 - 1} ${px0 + 3} ${py} ${pz0 + 3} minecraft:stone`);
        await rcon(`fill ${px0} ${py} ${pz0} ${px0 + 2} ${py} ${pz0 + 2} minecraft:water[level=0]`);
        await waitBlock(bot, px0, py, pz0, "water");

        async function countPoolBlocks(blockState) {
          let count = 0;
          for (let dx = 0; dx < 3; dx++) {
            for (let dz = 0; dz < 3; dz++) {
              const r = await rcon(`execute if block ${px0 + dx} ${py} ${pz0 + dz} ${blockState}`);
              if (passed(r)) count += 1;
            }
          }
          return count;
        }

        const initialWater = await countPoolBlocks("minecraft:water[level=0]");
        if (initialWater !== 9) {
          throw new Error(`3x3 pool did not initialize to 9 pure water sources (got ${initialWater})`);
        }

        await drink(bot, "feather_step", "氷上疾走になった");

        // Stand on the west stone rim facing east across the pool, then walk over it
        await rcon(`tp fugubot1 ${px0 - 0.35} ${platform.standY} ${pz0 + 1.5} -90 0`);
        await ctx.sleep(350);
        bot.physicsEnabled = true;
        bot.setControlState("forward", true);
        await ctx.sleep(1_000);
        bot.clearControlStates();
        bot.physicsEnabled = false;

        let frostedCount = await countPoolBlocks("minecraft:frosted_ice");
        if (frostedCount === 0) {
          // Fallback step onto center of pool in case client walk lagged
          await rcon(`tp fugubot1 ${px0 + 1.5} ${platform.standY} ${pz0 + 1.5} -90 0`);
          await ctx.sleep(350);
          frostedCount = await countPoolBlocks("minecraft:frosted_ice");
        }
        if (frostedCount < 1) {
          throw new Error("feather_step did not create any frosted_ice on the 3x3 water pool");
        }

        // Move bot >= 3.5 blocks away so applyFeatherStep stops extending the 2s ice timer
        await rcon(`tp fugubot1 ${platform.standX} ${platform.standY} ${platform.standZ}`);
        await ctx.sleep(2_600);

        const restoredWater = await until(
          "3x3 pool restored to 9/9 minecraft:water[level=0]",
          async () => {
            const w = await countPoolBlocks("minecraft:water[level=0]");
            const ice = await countPoolBlocks("minecraft:frosted_ice");
            return w === 9 && ice === 0 ? w : 0;
          },
          3_000,
          200
        );
        const remainingIce = await countPoolBlocks("minecraft:frosted_ice");
        if (restoredWater !== 9 || remainingIce !== 0) {
          throw new Error(`pool water restore failed: water=${restoredWater}/9 ice=${remainingIce}`);
        }

        // Clear feather_step and test decoy_clone (5s duration -> 0 armor_stands after 6s)
        await rcon("fugupotion clear fugubot1");
        await rcon("effect clear fugubot1");
        await rcon("effect give fugubot1 minecraft:resistance 1000000 1 true");
        await rcon("effect give fugubot1 minecraft:slow_falling 1000000 0 true");

        await drink(bot, "decoy_clone", "幻影デコイを展開した");
        const decoySpawned = await until(
          "decoy armor_stand spawned",
          async () => {
            const c = await countBoxEntities(
              "armor_stand",
              platform.x1,
              platform.y,
              platform.z1,
              19,
              6,
              19
            );
            return c >= 1 ? c : 0;
          },
          4_000,
          150
        );

        await ctx.sleep(6_000);
        const decoyAfter = await countBoxEntities(
          "armor_stand",
          platform.x1,
          platform.y,
          platform.z1,
          19,
          6,
          19
        );
        if (decoyAfter !== 0) {
          throw new Error(`decoy_clone armor_stand leaked after 6s: count=${decoyAfter}`);
        }

        await rcon("fugupotion clear fugubot1");
        await rcon("effect clear fugubot1");
        await rcon("effect give fugubot1 minecraft:resistance 1000000 1 true");
        await rcon("effect give fugubot1 minecraft:slow_falling 1000000 0 true");
        return `frosted_ice=${frostedCount} -> water=${restoredWater}/9 (ice=0); decoy=${decoySpawned} -> after6s=${decoyAfter}`;
      },
      60_000
    );

    await ctx.step(
      "2x2 dedicated 3D alchemy furnace (Fugu & Vanilla & refund & 2-click pickup & legacy/B-185 isolation)",
      async () => {
        // 5a) Switch to auto-stir via /alchemy toggle minigame
        const overview1 = await playerCommand(bot, "/alchemy", (t) => t.includes("かき混ぜミニゲーム:"));
        if (overview1.matched.includes("かき混ぜミニゲーム: ON")) {
          const tog = await playerCommand(bot, "/alchemy toggle minigame", (t) =>
            t.includes("かき混ぜミニゲームを OFF（自動攪拌）にしました")
          );
          ctx.note(`minigame toggle: ${tog.matched}`);
        } else {
          await playerCommand(bot, "/alchemy toggle minigame", (t) =>
            t.includes("かき混ぜミニゲームを ON にしました")
          );
          const togOff = await playerCommand(bot, "/alchemy toggle minigame", (t) =>
            t.includes("かき混ぜミニゲームを OFF（自動攪拌）にしました")
          );
          ctx.note(`minigame toggle cycle: ${togOff.matched}`);
        }

        // Record initial /alchemy dex discovery counts
        const dexBefore = await playerCommand(bot, "/alchemy dex", (t) => t.includes("発見済:"));
        const dexBeforeText = dexBefore.recent.join("\n");
        const discBeforeMatch = dexBeforeText.match(/Fugu錬金図鑑\s*\((\d+)\/23\)/);
        const discBefore = discBeforeMatch ? Number(discBeforeMatch[1]) : 0;
        const magnetBeforeMatch = dexBeforeText.match(/回収マグネット\((\d+)\)/);
        const magnetBefore = magnetBeforeMatch ? Number(magnetBeforeMatch[1]) : 0;

        // 5b) Obtain dedicated 2x2 furnace via /fugupotion givecauldron & place on ground
        const ax = platform.cx - 3;
        const ay = platform.standY;
        const az = platform.cz;
        const footprint = [
          [ax, ay, az],
          [ax + 1, ay, az],
          [ax, ay, az + 1],
          [ax + 1, ay, az + 1],
        ];

        await rcon("clear fugubot1");
        const giveCauldronMsgP = ctx.bots.waitMessage(
          bot,
          (t) => /禁断の錬金.*×1/.test(strip(t)),
          8_000
        );
        await rcon("fugupotion givecauldron fugubot1 1");
        await giveCauldronMsgP;
        await equipHotbar(bot, "cauldron");

        await rcon(`tp fugubot1 ${ax + 0.5} ${ay} ${az + 3.0} 180 35`);
        await ctx.sleep(300);
        await rightClickBlock(bot, ax, platform.y, az, 1.0);

        await until(
          "2x2 alchemy furnace BARRIERx4 placed",
          async () => {
            if (countItem(bot, "cauldron") !== 0) return false;
            for (const [bx, by, bz] of footprint) {
              const chk = await rcon(`execute if block ${bx} ${by} ${bz} minecraft:barrier`);
              if (!passed(chk)) return false;
            }
            return true;
          },
          6_000,
          150
        );
        const baseEntities = await until(
          "2x2 furnace item_display(>=3) & interaction(>=1) spawned",
          async () => {
            const counts = await countFurnaceEntities(ax, ay, az);
            return counts.items >= 3 && counts.inters >= 1 ? counts : null;
          },
          6_000,
          150
        );
        const baseAlchemyDisplays = await countAlchemyDisplaysNear(ax, ay, az);
        if (baseAlchemyDisplays.items < 3) {
          throw new Error(
            `countAlchemyDisplaysNear self-check failed after 2x2 furnace placement: expected items>=3, got items=${baseAlchemyDisplays.items} texts=${baseAlchemyDisplays.texts}`
          );
        }
        const baseItems = baseEntities.items;
        const baseTexts = baseEntities.texts;
        ctx.note(
          `2x2 furnace placed: item_display=${baseItems}, alchemy_item_display=${baseAlchemyDisplays.items}, text_display=${baseTexts}, interaction=${baseEntities.inters}`
        );

        // Verify Fail-Closed protection on support floor & 2x2 BARRIER footprint
        await rcon("give fugubot1 minecraft:diamond_pickaxe 1");
        await equipHotbar(bot, "diamond_pickaxe");
        const supportBlock = await waitBlock(bot, ax, platform.y, az, "stone");
        await bot.lookAt(supportBlock.position.offset(0.5, 1.0, 0.5), true).catch(() => {});
        await ctx.sleep(200);
        try {
          await bot.dig(supportBlock, true);
        } catch {
          digSeq += 1;
          bot._client.write("block_dig", {
            status: 0,
            location: supportBlock.position,
            face: 1,
            sequence: digSeq,
          });
          await ctx.sleep(500);
          digSeq += 1;
          bot._client.write("block_dig", {
            status: 2,
            location: supportBlock.position,
            face: 1,
            sequence: digSeq,
          });
        }
        await ctx.sleep(400);
        const floorIntact = await rcon(`execute if block ${ax} ${platform.y} ${az} minecraft:stone`);
        if (!passed(floorIntact)) {
          throw new Error(`protected support floor block was broken: ${floorIntact}`);
        }
        for (const [bx, by, bz] of footprint) {
          const barrierIntact = await rcon(`execute if block ${bx} ${by} ${bz} minecraft:barrier`);
          if (!passed(barrierIntact)) {
            throw new Error(`protected BARRIER footprint lost at ${bx},${by},${bz}: ${barrierIntact}`);
          }
        }

        async function insertByClick(itemName, expectedMinItems) {
          await rcon(`give fugubot1 minecraft:${itemName} 1`);
          await equipHotbar(bot, itemName);
          await rightClickFurnace(bot, ax, ay, az);
          try {
            await until(
              `${itemName} absorbed via furnace click`,
              async () => countItem(bot, itemName) === 0 && (await countFurnaceEntities(ax, ay, az)).items >= expectedMinItems,
              2_500,
              150
            );
          } catch {
            if (countItem(bot, itemName) > 0) {
              await equipHotbar(bot, itemName);
              await rightClickBlock(bot, ax, ay, az, 0.8);
            }
            await until(
              `${itemName} absorbed via BARRIER fallback`,
              async () => countItem(bot, itemName) === 0 && (await countFurnaceEntities(ax, ay, az)).items >= expectedMinItems,
              4_500,
              150
            );
          }
        }

        // 5c) Brew Vanilla Swiftness: drop nether_wart + right-click sugar + stick stir
        await rcon("clear fugubot1");
        await rcon(`tp fugubot1 ${ax + 0.69} ${ay} ${az + 2.25} 180 15`);
        await ctx.sleep(300);

        await rcon("give fugubot1 minecraft:nether_wart 1");
        await dropHeldOrToss(bot, "nether_wart");
        await until(
          "nether_wart absorbed into 2x2 furnace",
          async () => {
            const c = await countFurnaceEntities(ax, ay, az);
            return c.items >= baseItems + 1 && c.texts >= 1;
          },
          6_000,
          150
        );

        await insertByClick("sugar", baseItems + 2);

        await rcon("give fugubot1 minecraft:stick 1");
        await equipHotbar(bot, "stick");
        await rightClickFurnace(bot, ax, ay, az);
        try {
          await waitItem(bot, "potion", 3_000);
        } catch {
          await equipHotbar(bot, "stick");
          await rightClickBlock(bot, ax, ay, az, 0.8);
          await waitItem(bot, "potion", 4_500);
        }
        const swiftCheck = await rcon(
          'execute if items entity fugubot1 container.* minecraft:potion[minecraft:potion_contents={potion:"minecraft:swiftness"}]'
        );
        if (!passed(swiftCheck)) {
          const inv0 = await rcon("data get entity fugubot1 Inventory[0]");
          const inv1 = await rcon("data get entity fugubot1 Inventory[1]");
          throw new Error(
            `expected vanilla swiftness potion in inventory (check=${swiftCheck}): inv[0]=${inv0} | inv[1]=${inv1}`
          );
        }
        await until(
          "vanilla brew ingredient displays cleared",
          async () => {
            const c = await countFurnaceEntities(ax, ay, az);
            return c.items === baseItems && c.texts === baseTexts && c.inters >= 1;
          },
          4_000,
          150
        );

        // 5d) Brew Fugu magnet potion: redstone_block + iron_ingot + stick -> 回収マグネットの霊薬
        await rcon("clear fugubot1");
        await insertByClick("redstone_block", baseItems + 1);
        for (const [bx, by, bz] of footprint) {
          const placedRedstoneAbove = await rcon(`execute if block ${bx} ${by + 1} ${bz} minecraft:redstone_block`);
          if (passed(placedRedstoneAbove)) {
            throw new Error("redstone_block was placed in world instead of absorbed by 2x2 alchemy furnace");
          }
        }

        await insertByClick("iron_ingot", baseItems + 2);

        await rcon("give fugubot1 minecraft:stick 1");
        await equipHotbar(bot, "stick");
        const xpMsgP = ctx.bots.waitMessage(bot, (t) => strip(t).includes("XP"), 8_000);
        await rightClickFurnace(bot, ax, ay, az);
        try {
          await waitItem(bot, "potion", 3_000);
        } catch {
          await equipHotbar(bot, "stick");
          await rightClickBlock(bot, ax, ay, az, 0.8);
          await waitItem(bot, "potion", 4_500);
        }
        const xpLine = strip(await xpMsgP);
        ctx.note(`fugu brew progress: ${xpLine}`);
        const magnetItemsCheck = await rcon(
          'execute if items entity fugubot1 container.* minecraft:potion[minecraft:custom_data~{PublicBukkitValues:{"fugu_potions:kind":"magnet"}}]'
        );
        const magnetDataCheck = passed(magnetItemsCheck)
          ? ""
          : await rcon(
              'data get entity fugubot1 Inventory[{id:"minecraft:potion"}].components."minecraft:custom_data"'
            );
        if (!passed(magnetItemsCheck) && !magnetDataCheck.includes("magnet")) {
          const inv0 = await rcon("data get entity fugubot1 Inventory[0]");
          const inv1 = await rcon("data get entity fugubot1 Inventory[1]");
          throw new Error(
            `expected magnet Fugu potion in inventory (items=${magnetItemsCheck} data=${magnetDataCheck}): inv[0]=${inv0} | inv[1]=${inv1}`
          );
        }

        // Verify /alchemy & /alchemy dex count increased
        const dexAfter = await playerCommand(bot, "/alchemy dex", (t) => t.includes("発見済:"));
        const dexAfterText = dexAfter.recent.join("\n");
        const discAfterMatch = dexAfterText.match(/Fugu錬金図鑑\s*\((\d+)\/23\)/);
        const discAfter = discAfterMatch ? Number(discAfterMatch[1]) : 0;
        const magnetAfterMatch = dexAfterText.match(/回収マグネット\((\d+)\)/);
        const magnetAfter = magnetAfterMatch ? Number(magnetAfterMatch[1]) : 0;
        if (magnetAfter !== magnetBefore + 1) {
          throw new Error(`magnet brew count did not increase (${magnetBefore} -> ${magnetAfter}): ${dexAfterText}`);
        }
        if (magnetBefore === 0 && discAfter !== discBefore + 1) {
          throw new Error(`new discovery count did not increase (${discBefore} -> ${discAfter}): ${dexAfterText}`);
        }
        const overviewAfter = await playerCommand(bot, "/alchemy", (t) => t.includes("図鑑:"));
        if (!overviewAfter.matched.includes(`図鑑: ${discAfter}/23`)) {
          throw new Error(`/alchemy overview dex mismatch (${discAfter}/23): ${overviewAfter.matched}`);
        }

        // 5e) Insert 1 sugar -> Shift+Left returns ingredient -> 2x Shift+Left on empty furnace removes 2x2 (4x AIR, 0 entities, item returned)
        await rcon("clear fugubot1");
        await insertByClick("sugar", baseItems + 1);
        await rcon(`tp fugubot1 ${ax + 0.5} ${ay} ${az + 2.4} 180 20`);
        await ctx.sleep(300);

        await shiftLeftClickFurnace(bot, ax, ay, az, false);
        try {
          await until(
            "sugar refunded via Shift+Left",
            async () => {
              const c = await countFurnaceEntities(ax, ay, az);
              return countItem(bot, "sugar") >= 1 && c.items === baseItems && c.texts === baseTexts;
            },
            2_500,
            150
          );
        } catch {
          await shiftLeftClickFurnace(bot, ax, ay, az, true);
          await until(
            "sugar refunded via Shift+Left BARRIER fallback",
            async () => {
              const c = await countFurnaceEntities(ax, ay, az);
              return countItem(bot, "sugar") >= 1 && c.items === baseItems && c.texts === baseTexts;
            },
            3_000,
            150
          );
        }

        await ctx.sleep(350);
        await shiftLeftClickFurnace(bot, ax, ay, az, false);
        await ctx.sleep(450);
        await shiftLeftClickFurnace(bot, ax, ay, az, false);
        try {
          await until(
            "2x2 furnace 4x BARRIER restored to AIR",
            async () => {
              for (const [bx, by, bz] of footprint) {
                const chk = await rcon(`execute if block ${bx} ${by} ${bz} minecraft:air`);
                if (!passed(chk)) return false;
              }
              return true;
            },
            2_500,
            150
          );
        } catch {
          await shiftLeftClickFurnace(bot, ax, ay, az, true);
          await ctx.sleep(400);
          await shiftLeftClickFurnace(bot, ax, ay, az, true);
          await until(
            "2x2 furnace 4x BARRIER restored to AIR (BARRIER fallback)",
            async () => {
              for (const [bx, by, bz] of footprint) {
                const chk = await rcon(`execute if block ${bx} ${by} ${bz} minecraft:air`);
                if (!passed(chk)) return false;
              }
              return true;
            },
            3_500,
            150
          );
        }

        await ctx.sleep(400);
        const furnaceLeftEntities = await countFurnaceEntities(ax, ay, az);
        if (furnaceLeftEntities.total !== 0) {
          throw new Error(
            `2x2 furnace entities remained after pickup: items=${furnaceLeftEntities.items} texts=${furnaceLeftEntities.texts} inters=${furnaceLeftEntities.inters}`
          );
        }
        const furnaceRecovery = await until(
          "2x2 furnace item returned to inventory or ground",
          async () => {
            if (countItem(bot, "cauldron") >= 1) return "inventory";
            const nearDrop = await countBoxEntities("item", ax - 1, ay - 1, az - 1, 4, 4, 4);
            return nearDrop >= 1 ? "drop" : null;
          },
          3_000,
          150
        );
        ctx.note(`2x2 furnace pickup recovery=${furnaceRecovery}, sugar refunded`);

        // 5f) Legacy pedestal (magma_block + water_cauldron) & B-185 (campfire + water_cauldron) must NOT react to B-199
        const mx = platform.cx - 6;
        const my = platform.standY;
        const mz = platform.cz + 3;
        await rcon(`setblock ${mx} ${platform.y} ${mz} minecraft:magma_block`);
        await rcon(`setblock ${mx} ${my} ${mz} minecraft:water_cauldron[level=3]`);
        await waitBlock(bot, mx, my, mz, "water_cauldron");
        await rcon(`tp fugubot1 ${mx + 0.5} ${my} ${mz + 1.35} 180 25`);
        await ctx.sleep(300);

        await rcon("clear fugubot1");
        await rcon("give fugubot1 minecraft:nether_wart 1");
        await dropHeldOrToss(bot, "nether_wart");
        await ctx.sleep(1_500);
        const legacyDropDisplays = await countDisplaysNear(mx, my, mz);
        if (legacyDropDisplays.total !== 0) {
          throw new Error(
            `B-199 absorbed drop on legacy magma_block+water_cauldron: items=${legacyDropDisplays.items} texts=${legacyDropDisplays.texts}`
          );
        }
        await rcon("give fugubot1 minecraft:sugar 1");
        await equipHotbar(bot, "sugar");
        await rightClickBlock(bot, mx, my, mz, 0.8);
        await ctx.sleep(500);
        const legacyClickDisplays = await countDisplaysNear(mx, my, mz);
        if (legacyClickDisplays.total !== 0 || countItem(bot, "sugar") !== 1) {
          throw new Error(
            `B-199 consumed right-click on legacy magma_block+water_cauldron: displays=${legacyClickDisplays.total} sugar=${countItem(bot, "sugar")}`
          );
        }

        const bx = platform.cx - 3;
        const by = platform.standY;
        const bz = platform.cz - 6;
        await rcon(`setblock ${bx} ${platform.y} ${bz} minecraft:campfire[lit=true]`);
        await rcon(`setblock ${bx} ${by} ${bz} minecraft:water_cauldron[level=3]`);
        await waitBlock(bot, bx, by, bz, "water_cauldron");
        await rcon(`tp fugubot1 ${bx + 0.5} ${by} ${bz + 1.35} 180 25`);
        await ctx.sleep(300);

        await rcon("clear fugubot1");
        await rcon("give fugubot1 minecraft:nether_wart 1");
        await dropHeldOrToss(bot, "nether_wart");
        await ctx.sleep(1_500);
        const b185DropDisplays = await countAlchemyDisplaysNear(bx, by, bz);
        if (b185DropDisplays.total !== 0) {
          throw new Error(
            `B-199 absorbed drop on campfire cauldron (B-185 conflict): items=${b185DropDisplays.items} texts=${b185DropDisplays.texts}`
          );
        }

        await rcon("give fugubot1 minecraft:redstone_block 1");
        await equipHotbar(bot, "redstone_block");
        await rightClickBlock(bot, bx, by, bz, 0.8);
        await ctx.sleep(500);
        const b185ClickDisplays = await countAlchemyDisplaysNear(bx, by, bz);
        if (b185ClickDisplays.total !== 0 || countItem(bot, "redstone_block") !== 1) {
          throw new Error(
            `B-199 consumed right-click on campfire cauldron (B-185 conflict): alchemyDisplays=${b185ClickDisplays.total} redstone_block=${countItem(bot, "redstone_block")}`
          );
        }

        return `2x2_furnace(base=${baseItems}, floor_protected=ok); vanilla=swiftness; fugu=magnet(${magnetBefore}->${magnetAfter}, dex=${discBefore}->${discAfter}/23); refund+pickup=0_entities(${furnaceRecovery}); legacy_magma=0; b185_conflict=0`;
      },
      180_000
    );

    await ctx.step(
      "per-player 8 furnace placement limit & clean teardown",
      async () => {
        await rcon("clear fugubot1");
        await rcon(
          `fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:stone`
        );
        await rcon(
          `fill ${platform.x1} ${platform.standY} ${platform.z1} ${platform.x2} ${platform.standY + 3} ${platform.z2} minecraft:air`
        );
        await rcon("fugupotion givecauldron fugubot1 9");
        await until("9 alchemy furnace items in inventory", () => countItem(bot, "cauldron") === 9, 8_000);

        const ay = platform.standY;
        const slots8 = [
          [platform.cx - 7, platform.cz - 7],
          [platform.cx - 2, platform.cz - 7],
          [platform.cx + 3, platform.cz - 7],
          [platform.cx - 7, platform.cz - 2],
          [platform.cx - 2, platform.cz - 2],
          [platform.cx + 3, platform.cz - 2],
          [platform.cx - 7, platform.cz + 3],
          [platform.cx - 2, platform.cz + 3],
        ];
        const slot9 = [platform.cx + 3, platform.cz + 3];

        for (let i = 0; i < slots8.length; i += 1) {
          const [fx, fz] = slots8[i];
          await rcon(`tp fugubot1 ${fx + 0.5} ${ay} ${fz + 2.5} 180 35`);
          await ctx.sleep(200);
          await equipHotbar(bot, "cauldron");
          await rightClickBlock(bot, fx, platform.y, fz, 1.0);
          await until(
            `furnace #${i + 1}/8 placed`,
            async () =>
              countItem(bot, "cauldron") === 9 - (i + 1) &&
              passed(await rcon(`execute if block ${fx} ${ay} ${fz} minecraft:barrier`)),
            6_000,
            150
          );
        }

        // 9th placement must be refused without consuming item or placing BARRIER
        await rcon(`tp fugubot1 ${slot9[0] + 0.5} ${ay} ${slot9[1] + 2.5} 180 35`);
        await ctx.sleep(200);
        await equipHotbar(bot, "cauldron");
        const capMsgP = ctx.bots.waitMessage(
          bot,
          (t) => /設置上限.*8基/.test(strip(t)),
          6_000
        );
        await rightClickBlock(bot, slot9[0], platform.y, slot9[1], 1.0);
        const capLine = strip(await capMsgP);
        ctx.note(`9th furnace refusal: ${capLine}`);
        await ctx.sleep(350);
        if (countItem(bot, "cauldron") !== 1) {
          throw new Error(`9th furnace attempt consumed item (remaining=${countItem(bot, "cauldron")})`);
        }
        const ninthAir = await rcon(`execute if block ${slot9[0]} ${ay} ${slot9[1]} minecraft:air`);
        if (!passed(ninthAir)) {
          throw new Error(`9th furnace placed block despite 8-cap: ${ninthAir}`);
        }

        // Cleanly remove all 8 furnaces via 2-click Shift+Left
        for (let i = 0; i < slots8.length; i += 1) {
          const [fx, fz] = slots8[i];
          await rcon(`tp fugubot1 ${fx + 0.5} ${ay} ${fz + 2.4} 180 20`);
          await ctx.sleep(250);
          await shiftLeftClickFurnace(bot, fx, ay, fz, false);
          await ctx.sleep(400);
          await shiftLeftClickFurnace(bot, fx, ay, fz, false);
          try {
            await until(
              `furnace #${i + 1}/8 removed to AIR`,
              async () => passed(await rcon(`execute if block ${fx} ${ay} ${fz} minecraft:air`)),
              2_500,
              150
            );
          } catch {
            await shiftLeftClickFurnace(bot, fx, ay, fz, true);
            await ctx.sleep(400);
            await shiftLeftClickFurnace(bot, fx, ay, fz, true);
            await until(
              `furnace #${i + 1}/8 removed to AIR (BARRIER fallback)`,
              async () => passed(await rcon(`execute if block ${fx} ${ay} ${fz} minecraft:air`)),
              3_500,
              150
            );
          }
        }
        await ctx.sleep(350);
        const dx = platform.x2 - platform.x1 + 2;
        const dz = platform.z2 - platform.z1 + 2;
        for (const ent of ["item_display", "text_display", "interaction"]) {
          const rem = await countBoxEntities(ent, platform.x1 - 1, platform.y - 1, platform.z1 - 1, dx, 6, dz);
          if (rem !== 0) {
            throw new Error(`leftover ${ent}=${rem} after cleaning 8 furnaces`);
          }
        }
        await rcon("clear fugubot1");
        return `8/8 placed, 9th rejected (${capLine}), 8/8 cleaned (0 entities)`;
      },
      120_000
    );

    await ctx.step(
      "Lyla (potion trader) 5,000C alchemy furnace purchase & sell-refusal",
      async () => {
        const unlockReply = await rcon("fuguvillager unlock fugubot1 potion b238-live-test-fixture");
        if (!unlockReply.includes("リラ")) {
          throw new Error(`fuguvillager unlock potion failed: ${unlockReply}`);
        }
        const balBeforeCmd = await playerCommand(bot, "/fugu balance", (t) => t.includes("残高="));
        let bal = parseBalance(balBeforeCmd.matched);
        if (bal < 6_000) {
          const grantAmt = Math.ceil((6_500 - bal) * 1.2);
          const grantReply = await rcon(`fugujobs grant fugubot1 ${grantAmt}`);
          if (/使い方|不正|オフライン|不明|エラー|Unknown|Error|失敗/i.test(grantReply)) {
            throw new Error(`fugujobs grant failed: ${grantReply}`);
          }
          const balCheck = await playerCommand(bot, "/fugu balance", (t) => t.includes("残高="));
          bal = parseBalance(balCheck.matched);
          if (bal < 5_500) {
            throw new Error(`failed to fund fugubot1 for 5,000C furnace buy (bal=${bal})`);
          }
        }
        await rcon("clear fugubot1");

        function waitWindowTitle(titleSub, ms = 15_000) {
          return new Promise((resolve, reject) => {
            const timer = setTimeout(() => {
              bot.removeListener("windowOpen", onOpen);
              reject(new Error(`window timeout waiting for '${titleSub}'`));
            }, ms);
            function onOpen(win) {
              const t = windowTitle(win);
              if (titleSub && !t.includes(titleSub)) return;
              clearTimeout(timer);
              bot.removeListener("windowOpen", onOpen);
              resolve(win);
            }
            bot.on("windowOpen", onOpen);
          });
        }

        async function openShopByChat(chatText, titleSub) {
          const wait = lastCommandAt + COMMAND_GAP_MS - Date.now();
          if (wait > 0) await ctx.sleep(wait);
          const pending = waitWindowTitle(titleSub, 15_000);
          pending.catch(() => {});
          lastCommandAt = Date.now();
          bot.chat(chatText);
          const win = await pending;
          await ctx.sleep(400);
          return win;
        }

        const searchWin = await openShopByChat("/shop search 禁断の錬金炉", "検索: 禁断の錬金炉");
        let searchSlot = -1;
        for (let i = 0; i < 45; i += 1) {
          const s = searchWin.slots[i];
          if (!s || s.name !== "cauldron") continue;
          const blob = itemBlob(s);
          if (blob.includes("禁断の錬金炉") && blob.includes("リラ") && /(?:5,000|5000\.00)/.test(blob)) {
            searchSlot = i;
            break;
          }
        }
        if (searchSlot < 0) {
          throw new Error("alchemy_cauldron (5,000C / リラ) not found in /shop search 禁断の錬金炉");
        }

        const traderOpenP = waitWindowTitle("リラ", 15_000);
        traderOpenP.catch(() => {});
        await bot.clickWindow(searchSlot, 0, 0);
        const lylaWin = await traderOpenP;
        await ctx.sleep(400);

        const containerEnd = lylaWin.inventoryStart ?? lylaWin.slots.length - 36;
        const barBase = containerEnd - 9;
        let furnaceBuySlot = -1;
        for (let i = 0; i < barBase; i += 1) {
          const s = lylaWin.slots[i];
          if (!s || s.name !== "cauldron") continue;
          const blob = itemBlob(s);
          if (blob.includes("禁断の錬金炉") && /(?:5,000|5000\.00)/.test(blob) && blob.includes("設備・郵便でお届け")) {
            furnaceBuySlot = i;
            break;
          }
        }
        if (furnaceBuySlot < 0) {
          throw new Error("禁断の錬金炉 buy slot (5,000C) not found in Lyla BUY GUI");
        }

        const buyMark = chatHistory.length;
        const buyStartP = ctx.bots.waitMessage(
          bot,
          (t) => /購入中…|購入完了|購入受付を停止しています|失敗|購入できません|残高が足りません|売り切れ|購入上限/.test(strip(t)),
          15_000
        );
        await bot.clickWindow(furnaceBuySlot, 0, 0);
        const buyStartMsg = strip(await buyStartP);
        let buyOutcomeNote = "";
        if (buyStartMsg.includes("購入受付を停止しています")) {
          if (bot.currentWindow) {
            try {
              await bot.closeWindow(bot.currentWindow);
            } catch {
              // ignore
            }
            await ctx.sleep(300);
          }
          const balAfterGateCmd = await playerCommand(bot, "/fugu balance", (t) => t.includes("残高="));
          const balAfterGate = parseBalance(balAfterGateCmd.matched);
          if (balAfterGate !== bal) {
            throw new Error(`balance changed while purchase gate active (before=${bal}, after=${balAfterGate}): ${buyStartMsg}`);
          }
          ctx.note(`B-271 purchase gate active (balance unchanged=${bal}): ${buyStartMsg}`);
          await rcon("fugupotion givecauldron fugubot1 1");
          await until("alchemy cauldron in inventory for SELL refusal check", () => countItem(bot, "cauldron") >= 1, 10_000);
          buyOutcomeNote = `buy gated by B-271 (${buyStartMsg}, bal=${bal})`;
        } else {
          if (/失敗|購入できません|残高が足りません|売り切れ|購入上限/.test(buyStartMsg)) {
            throw new Error(`Lyla furnace buy did not start: ${buyStartMsg}`);
          }
          const buyDoneMsg = await until(
            "Lyla furnace purchase completion",
            () => chatHistory.slice(buyMark).find((l) => /購入完了|郵便|失敗|購入できません|残高が足りません|売り切れ|購入上限/.test(l)),
            15_000,
            150
          );
          if (/失敗|購入できません|残高が足りません|売り切れ|購入上限/.test(buyDoneMsg) && !/購入完了|郵便/.test(buyDoneMsg)) {
            throw new Error(`Lyla furnace purchase failed: ${buyDoneMsg}`);
          }
          // B-238: furnace is potion-trader (Lyla) equipment delivered by Core mail.
          if (bot.currentWindow) {
            try {
              await bot.closeWindow(bot.currentWindow);
            } catch {
              // ignore
            }
            await ctx.sleep(300);
          }
          try {
            const claimRes = await playerCommand(bot, "/fugu claim", (t) => /claimStatus=CLAIMED|郵便を .*受け取りました|mailbox empty/.test(t), 30_000);
            ctx.note(`claim: ${claimRes.matched}`);
          } catch (e) {
            ctx.note(`claim wait: ${e.message}`);
          }
          await until("purchased cauldron item in inventory", () => countItem(bot, "cauldron") >= 1, 15_000);
          buyOutcomeNote = `Lyla buy OK (${buyDoneMsg})`;
        }

        // Reopen Lyla GUI via /shop search (BUY window was closed before claim) for SELL verification.
        const reopenedSearchWin = await openShopByChat("/shop search 禁断の錬金炉", "検索: 禁断の錬金炉");
        let reopenedSearchSlot = -1;
        for (let i = 0; i < 45; i += 1) {
          const s = reopenedSearchWin.slots[i];
          if (!s || s.name !== "cauldron") continue;
          const blob = itemBlob(s);
          if (blob.includes("禁断の錬金炉") && blob.includes("リラ") && /(?:5,000|5000\.00)/.test(blob)) {
            reopenedSearchSlot = i;
            break;
          }
        }
        if (reopenedSearchSlot < 0) {
          throw new Error("alchemy_cauldron (5,000C / リラ) not found in /shop search 禁断の錬金炉 (reopen for SELL)");
        }
        const reopenedOpenP = waitWindowTitle("リラ", 15_000);
        reopenedOpenP.catch(() => {});
        await bot.clickWindow(reopenedSearchSlot, 0, 0);
        const reopenedWin = await reopenedOpenP;
        await ctx.sleep(400);

        // Switch to SELL tab (OFFSET_TAB_SELL = 5) and verify sell is refused
        const sellOpenP = waitWindowTitle("リラ", 15_000);
        sellOpenP.catch(() => {});
        await bot.clickWindow((reopenedWin.inventoryStart ?? reopenedWin.slots.length - 36) - 9 + 5, 0, 0);
        const sellWin = await sellOpenP;
        await ctx.sleep(400);

        const furnaceBottomSlot = findBottomSlot(sellWin, "cauldron");
        if (furnaceBottomSlot < 0) {
          throw new Error("purchased cauldron missing from SELL bottom inventory");
        }
        const sellRefuseP = ctx.bots.waitMessage(
          bot,
          (t) => /買い取れません|売却できません/.test(strip(t)),
          10_000
        );
        await bot.clickWindow(furnaceBottomSlot, 0, 0);
        const sellRefuseMsg = strip(await sellRefuseP);
        await ctx.sleep(300);
        if (countItem(bot, "cauldron") < 1) {
          throw new Error("alchemy furnace disappeared on sell attempt instead of being refused");
        }
        if (bot.currentWindow) {
          try {
            await bot.closeWindow(bot.currentWindow);
          } catch {
            // ignore
          }
          await ctx.sleep(250);
        }
        await rcon("clear fugubot1");
        return `${buyOutcomeNote}; sell refused (${sellRefuseMsg})`;
      },
      120_000
    );

    await ctx.step(
      "no fugu/via errors",
      async () => {
        const fresh = ctx.log.textSince(logStart);
        const fuguViaLines = fresh
          .split(/\r?\n/)
          .filter(
            (line) =>
              /(?:Exception|\bSEVERE\b|\bERROR\b)/.test(line) &&
              /(?:FuguPotions|ViaVersion|ViaBackwards|dev\.fugu\.potions)/.test(line)
          );
        if (fuguViaLines.length > 0) {
          throw new Error(`FuguPotions/Via errors in log: ${fuguViaLines.slice(0, 4).join(" | ")}`);
        }
        const scan = ctx.log.scanErrors();
        if (scan.fuguOrViaCount > 0) {
          const flagged = scan.lines.filter((b) => b.fuguOrVia).map((b) => b.text).slice(0, 3);
          throw new Error(`scanErrors found ${scan.fuguOrViaCount} Fugu/Via error(s): ${flagged.join(" | ")}`);
        }
        return "FuguPotions/Via Exception/SEVERE/ERROR = 0";
      },
      20_000
    );
  } finally {
    if (bot) {
      try {
        bot.clearControlStates();
        bot.physicsEnabled = false;
      } catch {
        // ignore
      }
    }
    for (const cmd of ["fugupotion clear fugubot1", "effect clear fugubot1", "clear fugubot1"]) {
      try {
        await rcon(cmd);
      } catch (err) {
        ctx.note(`cleanup ${cmd}: ${err.message}`);
      }
    }
    try {
      await cleanupPlatformArea();
    } catch (err) {
      ctx.note(`platform cleanup failed: ${err.message}`);
    }
  }
}
