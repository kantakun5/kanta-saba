// Extreme potions on the verify server. Bots drink in survival.
// Console RCON issues the commands, so the 11s player-command gap does not apply.
// Blocks placed for the platform and the grow ceiling are removed before exit.

export const budgetMs = 12 * 60 * 1000;

const PROBE = "fugu_potion_probe";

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

function strip(text) {
  return String(text ?? "").replace(/§./g, "");
}

function potionCount(bot) {
  return bot.inventory
    .items()
    .filter((item) => item && item.name === "potion")
    .reduce((sum, item) => sum + item.count, 0);
}

function difficultyName(text) {
  const match = String(text).match(/\b(peaceful|easy|normal|hard)\b/i);
  return match ? match[1].toLowerCase() : null;
}

function speedAmplifier(nbt) {
  const text = String(nbt);
  const at = text.indexOf("minecraft:speed");
  if (at < 0) return null;
  const window = text.slice(Math.max(0, at - 120), at + 120);
  const match = window.match(/amplifier:\s*(\d+)/);
  return match ? Number(match[1]) : 0;
}

export async function run(ctx) {
  const bots = {};
  let platform = null;
  let ceiling = null;
  let difficulty = null;
  let difficultyChanged = false;

  async function rcon(command) {
    return strip(await ctx.rcon.command(command));
  }

  async function attr(name, target = "fugubot1") {
    const raw = await rcon(`attribute ${target} ${name} get`);
    return { raw, value: lastNumber(raw) };
  }

  async function waitItem(bot, name, timeoutMs = 5_000) {
    const started = Date.now();
    while (Date.now() - started < timeoutMs) {
      const item = bot.inventory.items().find((it) => it && it.name === name);
      if (item) return item;
      await ctx.sleep(100);
    }
    const have = bot.inventory.items().map((it) => it && it.name).join(",");
    throw new Error(`no ${name} for ${bot.username}: ${have}`);
  }

  async function drink(bot, kind, needle, options = {}) {
    await rcon(`clear ${bot.username}`);
    if (!options.keep) {
      await rcon(`fugupotion clear ${bot.username}`);
    }
    const gave = await rcon(`fugupotion give ${bot.username} ${kind} 1`);
    const item = await waitItem(bot, "potion");
    const heard = ctx.bots.waitMessage(bot, (text) => strip(text).includes(needle), 12_000);
    await bot.equip(item, "hand");
    await bot.consume();
    const line = strip(await heard);
    return { line, gave };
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
      if ([below, feet, head, above].every((line) => /passed/i.test(line))) {
        platform = { x1: x - 4, y: y - 1, z1: z - 4, x2: x + 4, z2: z + 4, standX: x + 0.5, standY: y, standZ: z + 0.5 };
        await rcon(
          `fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:stone`
        );
        await rcon(`tp ${bot.username} ${platform.standX} ${platform.standY} ${platform.standZ}`);
        await ctx.sleep(600);
        return `${platform.standX} ${platform.standY} ${platform.standZ}`;
      }
    }
    throw new Error("no clear spot for the potion platform");
  }

  async function removePlatform() {
    if (!platform) return;
    await rcon(
      `fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:air`
    );
    platform = null;
  }

  async function frameShot(label) {
    if (platform) {
      await rcon(`tp fugubot2 ${platform.standX + 3} ${platform.standY} ${platform.standZ}`);
      await rcon("effect give fugubot2 minecraft:slow_falling 60 0 true");
    }
    await ctx.sleep(500);
    try {
      const height = label === "grow" ? 1.4 : 0.7;
      await bots.fugubot2.lookAt(bots.fugubot1.entity.position.offset(0, height, 0));
    } catch (err) {
      ctx.note(`look ${label}: ${err.message}`);
    }
    await ctx.sleep(250);
    await ctx.shot(bots.fugubot2, label);
  }

  async function removeCeiling() {
    if (!ceiling) return;
    await rcon(`fill ${ceiling.x1} ${ceiling.y} ${ceiling.z1} ${ceiling.x2} ${ceiling.y} ${ceiling.z2} minecraft:air`);
    ceiling = null;
  }

  try {
    await ctx.step("plugins up", async () => {
      const line = await ctx.log.waitFor(/FuguPotions enabled/, 30_000);
      return line.match(/FuguPotions enabled/)[0];
    }, 40_000);

    await ctx.step(
      "join bots survival",
      async () => {
        difficulty = difficultyName(await rcon("difficulty"));
        for (const name of ["fugubot1", "fugubot2", "fugubot3"]) {
          bots[name] = await ctx.bots.join(name, 90_000);
          bots[name].physicsEnabled = false;
          await rcon(`gamemode survival ${name}`);
          await rcon(`effect clear ${name}`);
          await rcon(`fugupotion clear ${name}`);
          await rcon(`effect give ${name} minecraft:resistance 1000000 1 true`);
          if (name !== "fugubot1") {
            await rcon(`effect give ${name} minecraft:slow_falling 1000000 0 true`);
          }
        }
        const spot = await placePlatform(bots.fugubot1);
        await rcon(`tp fugubot2 ${platform.standX + 3} ${platform.standY} ${platform.standZ}`);
        await rcon(`tp fugubot3 ${platform.standX} ${platform.standY} ${platform.standZ + 3}`);
        await ctx.sleep(500);
        return `difficulty=${difficulty} spot=${spot}`;
      },
      180_000
    );

    await ctx.step("gravity and size", async () => {
      const baseG = await attr("minecraft:gravity");
      const baseS = await attr("minecraft:scale");
      const baseF = await attr("minecraft:safe_fall_distance");
      assertNear(baseG.value, 0.08, 0.001, "base gravity", baseG.raw);
      assertNear(baseS.value, 1, 0.001, "base scale", baseS.raw);

      const low = await drink(bots.fugubot1, "low_gravity", "低重力になった");
      const lowG = await attr("minecraft:gravity");
      const lowF = await attr("minecraft:safe_fall_distance");
      assertNear(lowG.value, baseG.value * 0.5, 0.002, "low gravity", lowG.raw);
      assertNear(lowF.value, baseF.value + 6, 0.05, "safe fall", lowF.raw);

      const high = await drink(bots.fugubot1, "high_gravity", "高重力になった");
      const highG = await attr("minecraft:gravity");
      assertNear(highG.value, baseG.value * 1.8, 0.004, "high gravity", highG.raw);
      const fallAfterHigh = await attr("minecraft:safe_fall_distance");
      assertNear(fallAfterHigh.value, baseF.value, 0.05, "safe fall after high", fallAfterHigh.raw);

      const shrunk = await drink(bots.fugubot1, "shrink", "小さくなった");
      const shrinkS = await attr("minecraft:scale");
      assertNear(shrinkS.value, 0.5, 0.02, "shrink scale", shrinkS.raw);
      await frameShot("shrink");

      const grown = await drink(bots.fugubot1, "grow", "大きくなった");
      const growS = await attr("minecraft:scale");
      assertNear(growS.value, 1.5, 0.02, "grow scale", growS.raw);
      await frameShot("grow");

      await rcon("fugupotion clear fugubot1");
      const backG = await attr("minecraft:gravity");
      const backS = await attr("minecraft:scale");
      assertNear(backG.value, baseG.value, 0.002, "gravity cleared", backG.raw);
      assertNear(backS.value, baseS.value, 0.02, "scale cleared", backS.raw);
      return `g ${baseG.value}->${lowG.value}->${highG.value} fall ${baseF.value}->${lowF.value} scale ${shrinkS.value}/${growS.value}`;
    }, 90_000);

    await ctx.step("grow refused in a 2-high box", async () => {
      await rcon("fugupotion clear fugubot1");
      await rcon("clear fugubot1");
      const pos = bots.fugubot1.entity.position;
      const x = Math.floor(pos.x);
      const y = Math.floor(pos.y) + 2;
      const z = Math.floor(pos.z);
      ceiling = { x1: x - 1, y, z1: z - 1, x2: x + 1, z2: z + 1 };
      await rcon(`fill ${ceiling.x1} ${ceiling.y} ${ceiling.z1} ${ceiling.x2} ${ceiling.y} ${ceiling.z2} minecraft:stone`);
      const gave = await rcon("fugupotion give fugubot1 grow 1");
      const before = potionCount(bots.fugubot1);
      const item = await waitItem(bots.fugubot1, "potion");
      const heard = ctx.bots.waitMessage(bots.fugubot1, (text) => strip(text).includes("狭すぎて大きくなれない"), 12_000);
      await bots.fugubot1.equip(item, "hand");
      let consumeNote = "finished";
      try {
        await bots.fugubot1.consume();
      } catch (err) {
        consumeNote = err.message;
      }
      const line = strip(await heard);
      await ctx.sleep(400);
      const after = potionCount(bots.fugubot1);
      ctx.note(`grow refuse give=${gave} consume=${consumeNote} potions ${before}->${after} line=${line}`);
      if (after < 1) throw new Error(`grow potion was consumed: before=${before} after=${after}`);
      if (line.includes("大きくなった")) throw new Error(`grow was applied: ${line}`);
      await removeCeiling();
      const scale = await attr("minecraft:scale");
      assertNear(scale.value, 1, 0.02, "scale after refused grow", scale.raw);
      return `potions ${before}->${after} scale=${scale.value}`;
    }, 40_000);

    await ctx.step("amplify speed", async () => {
      await rcon("effect clear fugubot1");
      await rcon("fugupotion clear fugubot1");
      const given = await rcon("effect give fugubot1 minecraft:speed 120 0 true");
      await ctx.sleep(300);
      const before = await rcon("data get entity fugubot1 active_effects");
      const beforeAmp = speedAmplifier(before);
      const drank = await drink(bots.fugubot1, "amplify", "1段強まった");
      await ctx.sleep(300);
      const after = await rcon("data get entity fugubot1 active_effects");
      const afterAmp = speedAmplifier(after);
      ctx.note(`speed before: ${before}`);
      ctx.note(`speed after: ${after}`);
      ctx.note(`effect give: ${given}`);
      if (beforeAmp !== 0) throw new Error(`speed did not start at 0: ${beforeAmp} raw=${before}`);
      if (afterAmp !== 1) throw new Error(`speed did not rise to 1: ${afterAmp} raw=${after}`);
      if (!drank.line.includes("1段強まった")) throw new Error(drank.line);
      return `amplifier ${beforeAmp}->${afterAmp} (60s restore not waited)`;
    }, 40_000);

    await ctx.step("dealt and taken damage", async () => {
      await rcon("effect clear fugubot1");
      await rcon("effect give fugubot1 minecraft:slow_falling 1000000 0 true");
      await rcon("fugupotion clear fugubot1");
      await rcon(`kill @e[tag=${PROBE}]`);
      const diff = difficultyName(await rcon("difficulty")) || "";
      if (diff === "peaceful") {
        await rcon("difficulty easy");
        difficultyChanged = true;
      }
      const pos = bots.fugubot1.entity.position;
      const summoned = await rcon(
        `summon minecraft:zombie ${pos.x + 2} ${pos.y} ${pos.z} {Tags:["${PROBE}"],NoAI:1b,PersistenceRequired:1b,Health:40f}`
      );
      await rcon(`effect give @e[type=minecraft:zombie,tag=${PROBE}] minecraft:fire_resistance 300 0 true`);
      await ctx.sleep(400);
      async function zombieHealth() {
        const raw = await rcon(`data get entity @e[type=minecraft:zombie,tag=${PROBE},limit=1] Health`);
        return { raw, value: lastNumber(raw) };
      }
      const z0 = await zombieHealth();
      const hit0 = await rcon(
        `damage @e[type=minecraft:zombie,tag=${PROBE},limit=1] 4 minecraft:player_attack by fugubot1`
      );
      await ctx.sleep(300);
      const z1 = await zombieHealth();
      const plain = z0.value - z1.value;
      if (!(plain > 0)) throw new Error(`baseline hit missed: ${z0.raw} -> ${z1.raw} cmd=${hit0}`);
      const dealt = await drink(bots.fugubot1, "dealt_up", "与ダメ増になった");
      const z2 = await zombieHealth();
      const hit1 = await rcon(
        `damage @e[type=minecraft:zombie,tag=${PROBE},limit=1] 4 minecraft:player_attack by fugubot1`
      );
      await ctx.sleep(300);
      const z3 = await zombieHealth();
      const boosted = z2.value - z3.value;
      if (/No entity was found/i.test(z2.raw + z3.raw + hit1)) {
        throw new Error(`zombie missing for dealt_up hit: ${hit1} | ${z2.raw} | ${z3.raw}`);
      }
      ctx.note(`dealt summon=${summoned} hit0=${hit0} hit1=${hit1}`);
      ctx.note(`dealt health ${z0.raw} | ${z1.raw} | ${z2.raw} | ${z3.raw}`);
      assertNear(boosted, plain * 1.4, 0.35, "dealt_up delta", `${plain} -> ${boosted}`);

      await rcon("effect give fugubot1 minecraft:instant_health 1 10 true");
      await ctx.sleep(400);
      const h0 = bots.fugubot1.health;
      const take0 = await rcon(
        `damage fugubot1 4 minecraft:mob_attack by @e[type=minecraft:zombie,tag=${PROBE},limit=1]`
      );
      await ctx.sleep(300);
      const h1 = bots.fugubot1.health;
      const plainTaken = h0 - h1;
      await rcon("effect give fugubot1 minecraft:instant_health 1 10 true");
      await ctx.sleep(400);
      const taken = await drink(bots.fugubot1, "taken_up", "被ダメ増になった");
      const h2 = bots.fugubot1.health;
      const take1 = await rcon(
        `damage fugubot1 4 minecraft:mob_attack by @e[type=minecraft:zombie,tag=${PROBE},limit=1]`
      );
      await ctx.sleep(300);
      const h3 = bots.fugubot1.health;
      const boostedTaken = h2 - h3;
      ctx.note(`taken ${take0} | ${take1} health ${h0}->${h1} then ${h2}->${h3}`);
      ctx.note(`dealt line=${dealt.line} taken line=${taken.line}`);
      assertNear(boostedTaken, plainTaken * 1.4, 0.45, "taken_up delta", `${plainTaken} -> ${boostedTaken}`);
      await rcon(`kill @e[tag=${PROBE}]`);
      return `dealt ${plain}->${boosted} taken ${plainTaken}->${boostedTaken}`;
    }, 70_000);

    await ctx.step("food double and half", async () => {
      async function serverFood() {
        const raw = await rcon("data get entity fugubot1 foodLevel");
        if (/entity data:\s*-?\d/.test(raw)) return lastNumber(raw);
        return bots.fugubot1.food;
      }
      async function drainToEmpty() {
        if (platform) {
          await rcon(`tp fugubot1 ${platform.standX} ${platform.standY} ${platform.standZ}`);
        }
        if (bots.fugubot1.health <= 0) await ctx.sleep(1500);
        await rcon("effect give fugubot1 minecraft:slow_falling 120 0 true");
        await rcon("effect give fugubot1 minecraft:hunger 40 255 true");
        const started = Date.now();
        let level = 20;
        while (Date.now() - started < 25_000) {
          level = await serverFood();
          if (level <= 0) break;
          await ctx.sleep(400);
        }
        await rcon("effect clear fugubot1 minecraft:hunger");
        await ctx.sleep(300);
        level = await serverFood();
        if (level > 0) {
          const effects = await rcon("data get entity fugubot1 active_effects");
          throw new Error(`hunger left food at ${level}; effects=${effects}`);
        }
      }
      async function eatBread() {
        const item = await waitItem(bots.fugubot1, "bread");
        await bots.fugubot1.equip(item, "hand");
        await bots.fugubot1.consume();
        await ctx.sleep(400);
      }
      await rcon("effect clear fugubot1");
      await rcon("fugupotion clear fugubot1");
      await rcon("clear fugubot1");
      await rcon("give fugubot1 minecraft:bread 8");
      await drainToEmpty();
      await eatBread();
      await eatBread();
      const at10 = await serverFood();
      if (at10 !== 10) throw new Error(`food after two breads is ${at10}, expected 10`);
      const doubled = await drink(bots.fugubot1, "food_double", "満腹2倍になった");
      await rcon("give fugubot1 minecraft:bread 1");
      await eatBread();
      const afterDouble = await serverFood();
      if (afterDouble !== 20) {
        throw new Error(`food_double ${at10}->${afterDouble} line=${doubled.line}`);
      }

      await rcon("fugupotion clear fugubot1");
      await drainToEmpty();
      await rcon("give fugubot1 minecraft:bread 4");
      await eatBread();
      await eatBread();
      const again = await serverFood();
      if (again !== 10) throw new Error(`food reset is ${again}`);
      const halved = await drink(bots.fugubot1, "food_half", "満腹半分になった");
      await rcon("give fugubot1 minecraft:bread 1");
      await eatBread();
      const afterHalf = await serverFood();
      if (afterHalf !== 12) {
        throw new Error(`food_half ${again}->${afterHalf} line=${halved.line}`);
      }
      return `double ${at10}->${afterDouble} half ${again}->${afterHalf}`;
    }, 120_000);

    await ctx.step("smell slip and fov", async () => {
      const logAt = ctx.log.length();
      const smell = await drink(bots.fugubot1, "poop_smell", "臭いパーティクルが出はじめた");
      const slip = await drink(bots.fugubot1, "poop_slip", "足元が滑るようになった");
      const wide = await drink(bots.fugubot1, "fov_wide", "広視野になった");
      const narrow = await drink(bots.fugubot1, "fov_narrow", "狭視野になった");
      for (const line of [wide.line, narrow.line]) {
        if (line.includes("演出オフ中")) throw new Error(`unexpected opt-out suffix: ${line}`);
      }
      const fresh = ctx.log.textSince(logAt);
      const trouble = fresh
        .split(/\r?\n/)
        .filter((line) => /Exception|SEVERE|\bERROR\b/.test(line) && /[Pp]otion|[Ff]ov|FuguPotions|CompanionFov/.test(line));
      if (trouble.length) throw new Error(trouble.slice(0, 4).join(" | "));
      return `smell+slip ok; fov lines without 演出オフ中; potion log errors=0`;
    }, 60_000);

    await ctx.step("milk clears gravity and scale", async () => {
      await rcon("effect clear fugubot1");
      await rcon("fugupotion clear fugubot1");
      await drink(bots.fugubot1, "low_gravity", "低重力になった");
      await drink(bots.fugubot1, "shrink", "小さくなった", { keep: true });
      const midG = await attr("minecraft:gravity");
      const midS = await attr("minecraft:scale");
      assertNear(midG.value, 0.04, 0.002, "milk setup gravity", midG.raw);
      assertNear(midS.value, 0.5, 0.02, "milk setup scale", midS.raw);
      await rcon("clear fugubot1");
      const heard = ctx.bots.waitMessage(bots.fugubot1, (text) => strip(text).includes("牛乳で解除"), 12_000);
      await rcon("item replace entity fugubot1 hotbar.0 with minecraft:milk_bucket");
      const milk = await waitItem(bots.fugubot1, "milk_bucket");
      await bots.fugubot1.equip(milk, "hand");
      await bots.fugubot1.consume();
      const line = strip(await heard);
      await ctx.sleep(300);
      const endG = await attr("minecraft:gravity");
      const endS = await attr("minecraft:scale");
      assertNear(endG.value, 0.08, 0.002, "gravity after milk", endG.raw);
      assertNear(endS.value, 1, 0.02, "scale after milk", endS.raw);
      if (!line.includes("低重力") || !line.includes("小さくなる")) {
        throw new Error(`milk line missing names: ${line}`);
      }
      return `gravity ${midG.value}->${endG.value} scale ${midS.value}->${endS.value}`;
    }, 40_000);

    await ctx.step("relog clears", async () => {
      await drink(bots.fugubot1, "low_gravity", "低重力になった");
      const on = await attr("minecraft:gravity");
      assertNear(on.value, 0.04, 0.002, "gravity before relog", on.raw);
      const left = ctx.log.waitFor(/fugubot1 left the game/, 20_000);
      bots.fugubot1.quit("potion relog");
      await left;
      await ctx.sleep(500);
      bots.fugubot1 = await ctx.bots.join("fugubot1", 90_000);
      bots.fugubot1.physicsEnabled = false;
      await rcon("gamemode survival fugubot1");
      if (platform) {
        await rcon(`tp fugubot1 ${platform.standX} ${platform.standY} ${platform.standZ}`);
      }
      await ctx.sleep(800);
      const back = await attr("minecraft:gravity");
      assertNear(back.value, 0.08, 0.002, "gravity after relog", back.raw);
      return `gravity ${on.value}->${back.value}`;
    }, 90_000);
  } finally {
    try {
      await removeCeiling();
    } catch (err) {
      ctx.note(`ceiling cleanup: ${err.message}`);
    }
    try {
      await rcon(`kill @e[tag=${PROBE}]`);
    } catch (err) {
      ctx.note(`kill probes: ${err.message}`);
    }
    for (const name of ["fugubot1", "fugubot2", "fugubot3"]) {
      try {
        await rcon(`fugupotion clear ${name}`);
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
    if (difficultyChanged && difficulty) {
      try {
        const restored = await rcon(`difficulty ${difficultyName(difficulty) || difficulty}`);
        ctx.note(`difficulty restored: ${restored}`);
      } catch (err) {
        ctx.note(`difficulty restore failed: ${err.message}`);
        throw err;
      }
    }
  }
}
