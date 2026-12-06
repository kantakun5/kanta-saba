// B-187: Romance Potions (10 new kinds), Feather Step water restore, Decoy cleanup,
// Physical Forbidden Alchemy Cauldron (Vanilla + Fugu + zero-loss refund + custom cauldron + B-185 safety).
// Bot: fugubot1 only (survival). Player chat commands stay >= 11s apart.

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

  async function countBoxEntities(type, x, y, z, dx = 3, dy = 4, dz = 3) {
    const raw = await rcon(
      `execute if entity @e[type=minecraft:${type},x=${x},y=${y},z=${z},dx=${dx},dy=${dy},dz=${dz}]`
    );
    return parseEntityCount(raw);
  }

  async function countDisplaysNear(x, y, z) {
    const items = await countBoxEntities("item_display", x - 1, y - 1, z - 1, 3, 4, 3);
    const texts = await countBoxEntities("text_display", x - 1, y - 1, z - 1, 3, 4, 3);
    return { items, texts, total: items + texts };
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
    for (const ent of ["item", "item_display", "text_display", "armor_stand"]) {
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
      "physical alchemy cauldron (Fugu & Vanilla & refund & B-185 safety)",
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

        // 5b) Setup magma_block + water_cauldron[level=3]
        const ax = platform.cx - 3;
        const ay = platform.standY;
        const az = platform.cz;
        await rcon(`setblock ${ax} ${platform.y} ${az} minecraft:magma_block`);
        await rcon(`setblock ${ax} ${ay} ${az} minecraft:water_cauldron[level=3]`);
        await waitBlock(bot, ax, ay, az, "water_cauldron");
        await rcon(`tp fugubot1 ${ax + 0.5} ${ay} ${az + 1.35} 180 25`);
        await ctx.sleep(300);

        // Drop nether_wart + right-click sugar + stir with stick -> Vanilla Swiftness Potion
        await rcon("clear fugubot1");
        await rcon("give fugubot1 minecraft:nether_wart 1");
        await dropHeldOrToss(bot, "nether_wart");
        await until(
          "nether_wart absorbed into alchemy cauldron",
          async () => (await countDisplaysNear(ax, ay, az)).items >= 1,
          6_000,
          150
        );

        await rcon("give fugubot1 minecraft:sugar 1");
        await equipHotbar(bot, "sugar");
        await rightClickBlock(bot, ax, ay, az, 0.8);
        await until(
          "sugar absorbed into alchemy cauldron",
          async () => countItem(bot, "sugar") === 0 && (await countDisplaysNear(ax, ay, az)).items >= 2,
          6_000,
          150
        );

        await rcon("give fugubot1 minecraft:stick 1");
        await equipHotbar(bot, "stick");
        await rightClickBlock(bot, ax, ay, az, 0.8);
        await waitItem(bot, "potion", 6_000);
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
          "vanilla brew displays cleared",
          async () => (await countDisplaysNear(ax, ay, az)).total === 0,
          4_000,
          150
        );

        // 5c) Brew Fugu magnet potion: redstone_block + iron_ingot + stick -> 回収マグネットの霊薬
        await rcon("clear fugubot1");
        await rcon("give fugubot1 minecraft:redstone_block 1");
        await equipHotbar(bot, "redstone_block");
        await rightClickBlock(bot, ax, ay, az, 0.8);
        await until(
          "redstone_block absorbed into alchemy cauldron",
          async () => countItem(bot, "redstone_block") === 0 && (await countDisplaysNear(ax, ay, az)).items >= 1,
          6_000,
          150
        );
        const placedRedstoneAbove = await rcon(`execute if block ${ax} ${ay + 1} ${az} minecraft:redstone_block`);
        if (passed(placedRedstoneAbove)) {
          throw new Error("redstone_block was placed in world instead of absorbed by alchemy cauldron");
        }

        await rcon("give fugubot1 minecraft:iron_ingot 1");
        await equipHotbar(bot, "iron_ingot");
        await rightClickBlock(bot, ax, ay, az, 0.8);
        await until(
          "iron_ingot absorbed into alchemy cauldron",
          async () => countItem(bot, "iron_ingot") === 0 && (await countDisplaysNear(ax, ay, az)).items >= 2,
          6_000,
          150
        );

        await rcon("give fugubot1 minecraft:stick 1");
        await equipHotbar(bot, "stick");
        const xpMsgP = ctx.bots.waitMessage(bot, (t) => strip(t).includes("XP"), 8_000);
        await rightClickBlock(bot, ax, ay, az, 0.8);
        await waitItem(bot, "potion", 6_000);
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

        // 5d) Custom cauldron item: /fugupotion givecauldron fugubot1 1 -> place -> insert ingredient -> break -> zero-loss refund & 0 displays
        await rcon("clear fugubot1");
        const giveCauldronMsgP = ctx.bots.waitMessage(
          bot,
          (t) => strip(t).includes("禁断の錬金釜 ×1"),
          8_000
        );
        await rcon("fugupotion givecauldron fugubot1 1");
        await giveCauldronMsgP;
        await equipHotbar(bot, "cauldron");

        const cxCustom = platform.cx - 6;
        const cyCustom = platform.standY;
        const czCustom = platform.cz + 3;
        await rcon(`tp fugubot1 ${cxCustom + 0.5} ${cyCustom} ${czCustom + 1.6} 180 25`);
        await ctx.sleep(300);
        await rightClickBlock(bot, cxCustom, platform.y, czCustom, 1.0);
        await until(
          "custom alchemy cauldron placed as water_cauldron[level=3]",
          async () => passed(await rcon(`execute if block ${cxCustom} ${cyCustom} ${czCustom} minecraft:water_cauldron[level=3]`)),
          5_000,
          150
        );
        const customCauldronBlock = await waitBlock(bot, cxCustom, cyCustom, czCustom, "water_cauldron");

        // Insert sugar into custom cauldron so displays spawn, then dig to verify zero-loss refund & 0 leftover displays
        await rcon("give fugubot1 minecraft:sugar 1");
        await equipHotbar(bot, "sugar");
        await rightClickBlock(bot, cxCustom, cyCustom, czCustom, 0.8);
        await until(
          "custom cauldron displays spawned",
          async () => {
            const d = await countDisplaysNear(cxCustom, cyCustom, czCustom);
            return d.items >= 1 && d.texts >= 1;
          },
          5_000,
          150
        );

        await rcon("give fugubot1 minecraft:diamond_pickaxe 1");
        await equipHotbar(bot, "diamond_pickaxe");
        await bot.lookAt(customCauldronBlock.position.offset(0.5, 0.5, 0.5), true);
        await ctx.sleep(200);
        try {
          await bot.dig(customCauldronBlock, true);
        } catch (err) {
          ctx.note(`bot.dig fallback to block_dig packet: ${err.message}`);
          digSeq += 1;
          bot._client.write("block_dig", {
            status: 0,
            location: customCauldronBlock.position,
            face: 1,
            sequence: digSeq,
          });
          await ctx.sleep(500);
          digSeq += 1;
          bot._client.write("block_dig", {
            status: 2,
            location: customCauldronBlock.position,
            face: 1,
            sequence: digSeq,
          });
        }
        await until(
          "custom cauldron broken to air",
          async () => passed(await rcon(`execute if block ${cxCustom} ${cyCustom} ${czCustom} minecraft:air`)),
          5_000,
          150
        );
        await ctx.sleep(400);
        const customDisplaysLeft = await countDisplaysNear(cxCustom, cyCustom, czCustom);
        if (customDisplaysLeft.total !== 0) {
          throw new Error(
            `custom cauldron displays remained after break: items=${customDisplaysLeft.items} texts=${customDisplaysLeft.texts}`
          );
        }
        if (countItem(bot, "sugar") < 1) {
          throw new Error(`zero-loss refund failed: sugar not returned to fugubot1 on cauldron break`);
        }
        const cauldronInvOrDrop = await until(
          "custom cauldron item returned to inventory or ground",
          async () => {
            if (countItem(bot, "cauldron") >= 1) return "inventory";
            const nearDrop = await countBoxEntities("item", cxCustom - 1, cyCustom - 1, czCustom - 1, 3, 4, 3);
            return nearDrop >= 1 ? "drop" : null;
          },
          3_000,
          150
        );
        ctx.note(`custom cauldron break recovery=${cauldronInvOrDrop}, sugar refunded`);

        // 5e) B-185 safety: campfire[lit=true] + water_cauldron[level=3] must NOT be absorbed by B-187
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
        const b185DropDisplays = await countDisplaysNear(bx, by, bz);
        if (b185DropDisplays.total !== 0) {
          throw new Error(
            `B-187 absorbed drop on campfire cauldron (B-185 conflict): items=${b185DropDisplays.items} texts=${b185DropDisplays.texts}`
          );
        }

        await rcon("give fugubot1 minecraft:sugar 1");
        await equipHotbar(bot, "sugar");
        await rightClickBlock(bot, bx, by, bz, 0.8);
        await ctx.sleep(500);
        const b185ClickDisplays = await countDisplaysNear(bx, by, bz);
        if (b185ClickDisplays.total !== 0 || countItem(bot, "sugar") !== 1) {
          throw new Error(
            `B-187 consumed right-click on campfire cauldron (B-185 conflict): displays=${b185ClickDisplays.total} sugar=${countItem(bot, "sugar")}`
          );
        }

        return `vanilla=swiftness; fugu=magnet(${magnetBefore}->${magnetAfter}, dex=${discBefore}->${discAfter}/23); custom_cauldron=0_displays(${cauldronInvOrDrop}); b185_conflict=0`;
      },
      150_000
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
