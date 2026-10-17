// B-089. Day-mob cap at 26, then catch-up mob-damage cut.
// Restores /difficulty setday and each bot's /progress set before exit.
// Console RCON has fugu.difficulty.admin and fugu.progress.grant.
// A nearby player is required so the player-variable modifier can read %fugu_server_day%.
// Do not run this from the implementation chat.

export const budgetMs = 8 * 60 * 1000;

const BOTS = ["fugubot1", "fugubot2"];
const TAG = "fugu_lm_cap";

function lastNumber(text) {
  const nums = String(text).match(/-?\d+(?:\.\d+)?/g);
  if (!nums) return null;
  return Number(nums[nums.length - 1]);
}

function dayFromStatus(text) {
  const match = String(text).match(/Day\s+(\d+)/i);
  if (!match) return null;
  return Number(match[1]);
}

function strip(text) {
  return String(text ?? "").replace(/§./g, "");
}

function assertNear(actual, expected, tolerance, label, raw) {
  if (actual == null || Number.isNaN(actual)) {
    throw new Error(`${label} not numeric: ${raw}`);
  }
  if (Math.abs(actual - expected) > tolerance) {
    throw new Error(`${label} ${actual} expected ${expected} ± ${tolerance} raw=${raw}`);
  }
}

export async function run(ctx) {
  const bots = {};
  const originalXp = {};
  let originalDay = null;
  let failure = null;

  async function rcon(command) {
    return strip(await ctx.rcon.command(command));
  }

  async function swing(name) {
    const bot = bots[name];
    if (!bot || typeof bot.swingArm !== "function") {
      throw new Error(`cannot swing ${name}`);
    }
    await bot.swingArm("right");
  }

  async function zombieStat(attribute) {
    return rcon(
      `execute at fugubot1 run attribute @e[type=zombie,tag=${TAG},limit=1,sort=nearest] minecraft:${attribute} get`
    );
  }

  async function summonZombie() {
    await rcon(`kill @e[tag=${TAG}]`);
    const summoned = await rcon(
      `execute at fugubot1 run summon minecraft:zombie ~ ~ ~ {Tags:["${TAG}"],NoAI:1b,PersistenceRequired:1b}`
    );
    await ctx.sleep(1500);
    const zombie = `@e[type=zombie,tag=${TAG},limit=1,sort=nearest]`;
    await rcon(`item replace entity ${zombie} weapon.mainhand with minecraft:air`);
    await rcon(`item replace entity ${zombie} weapon.offhand with minecraft:air`);
    await ctx.sleep(300);
    return summoned;
  }

  async function attackNear(expected, tolerance) {
    let raw = "";
    const deadline = Date.now() + 4_000;
    do {
      raw = await zombieStat("attack_damage");
      const value = lastNumber(raw);
      if (value != null && Math.abs(value - expected) <= tolerance) return raw;
      await ctx.sleep(400);
    } while (Date.now() < deadline);
    return raw;
  }

  async function readHealth(name) {
    const raw = await rcon(`data get entity ${name} Health`);
    return { raw, value: lastNumber(raw) };
  }

  async function prepareHurt(name) {
    await rcon(`gamemode survival ${name}`);
    await rcon(`clear ${name}`);
    await rcon(`effect clear ${name}`);
    for (const slot of ["armor.head", "armor.chest", "armor.legs", "armor.feet", "weapon.offhand"]) {
      await rcon(`item replace entity ${name} ${slot} with minecraft:air`);
    }
    await rcon(`data merge entity ${name} {Health:20f,AbsorptionAmount:0f,Fire:0s,HurtTime:0s}`);
    await rcon(`effect give ${name} minecraft:instant_health 1 20 true`);
    const deadline = Date.now() + 2_000;
    let health = await readHealth(name);
    while ((health.value == null || health.value < 19) && Date.now() < deadline) {
      await ctx.sleep(200);
      health = await readHealth(name);
    }
    if (health.value == null || health.value < 19) {
      throw new Error(`${name} not healed: ${health.raw}`);
    }
    await swing(name);
  }

  async function hit(name, amount, cause, by) {
    await prepareHurt(name);
    const before = await readHealth(name);
    const cmd = by
      ? `damage ${name} ${amount} ${cause} by ${by}`
      : `damage ${name} ${amount} ${cause}`;
    const dealt = await rcon(cmd);
    await ctx.sleep(200);
    const after = await readHealth(name);
    ctx.note(`${name} ${cause} ${dealt} :: ${before.raw} -> ${after.raw}`);
    if (before.value == null || after.value == null) {
      throw new Error(`${name} health not numeric: ${before.raw} -> ${after.raw}`);
    }
    return { loss: before.value - after.value, dealt };
  }

  try {
    await ctx.step("lm rules loaded", async () => {
      const text = ctx.log.textSince(0);
      if (/unable to read file rules\.yml/.test(text)) {
        throw new Error("LevelledMobs still cannot read rules.yml");
      }
      if (/rules config was null/.test(text)) {
        throw new Error("rules config was null");
      }
      if (!/\[LevelledMobs\] Start-up complete/.test(text)) {
        throw new Error("LevelledMobs startup line missing");
      }
      return "no rules.yml syntax error";
    });

    await ctx.step(
      "join bots",
      async () => {
        for (const name of BOTS) {
          bots[name] = await ctx.bots.join(name, 90_000);
          await rcon(`gamemode creative ${name}`);
        }
        await rcon(`execute at fugubot1 run kill @e[type=warden,distance=..80]`);
        return "fugubot1 fugubot2";
      },
      180_000
    );

    await ctx.step("read operating day", async () => {
      const status = await rcon("difficulty status");
      const papi = await rcon("papi parse fugubot1 %fugu_server_day%");
      originalDay = dayFromStatus(status);
      ctx.note(`difficulty status: ${status}`);
      ctx.note(`papi server_day: ${papi}`);
      if (!originalDay) throw new Error(`could not read day from: ${status}`);
      if (lastNumber(papi) !== originalDay) {
        throw new Error(`papi day ${papi} != status day ${originalDay}`);
      }
      for (const name of BOTS) {
        const progress = await rcon(`progress ${name}`);
        const nums = progress.match(/進捗 (\d+) \/ 目安 (\d+)/);
        if (!nums) throw new Error(`progress line missing: ${progress}`);
        originalXp[name] = Number(nums[1]);
        ctx.note(`${name} progress ${progress}`);
      }
      return `day=${originalDay}`;
    });

    await ctx.step("day 11 is about +80%", async () => {
      const set = await rcon("difficulty setday 11");
      ctx.note(`setday: ${set}`);
      const summoned = await summonZombie();
      const hpRaw = await zombieStat("max_health");
      const atkRaw = await attackNear(5.4, 0.2);
      ctx.note(`summon: ${summoned}`);
      ctx.note(`hp: ${hpRaw}`);
      ctx.note(`atk: ${atkRaw}`);
      assertNear(lastNumber(hpRaw), 36, 0.6, "day 11 zombie max_health", hpRaw);
      assertNear(lastNumber(atkRaw), 5.4, 0.2, "day 11 zombie attack_damage", atkRaw);
      return `hp=${lastNumber(hpRaw)} atk=${lastNumber(atkRaw)}`;
    }, 60_000);

    let cappedHp = null;
    await ctx.step("day 26 is 3x", async () => {
      await rcon("difficulty setday 26");
      await summonZombie();
      const hpRaw = await zombieStat("max_health");
      const atkRaw = await attackNear(9, 0.3);
      ctx.note(`day 26 hp: ${hpRaw}`);
      ctx.note(`day 26 atk: ${atkRaw}`);
      cappedHp = lastNumber(hpRaw);
      assertNear(cappedHp, 60, 1.0, "day 26 zombie max_health", hpRaw);
      assertNear(lastNumber(atkRaw), 9, 0.3, "day 26 zombie attack_damage", atkRaw);
      return `hp=${cappedHp}`;
    }, 60_000);

    await ctx.step("day 40 stays at the day 26 cap", async () => {
      const set = await rcon("difficulty setday 40");
      const status = await rcon("difficulty status");
      ctx.note(`setday: ${set}`);
      ctx.note(`status: ${status}`);
      if (dayFromStatus(status) !== 40) throw new Error(`status not day 40: ${status}`);
      await summonZombie();
      const hpRaw = await zombieStat("max_health");
      const atkRaw = await attackNear(9, 0.3);
      ctx.note(`day 40 hp: ${hpRaw}`);
      ctx.note(`day 40 atk: ${atkRaw}`);
      const hp = lastNumber(hpRaw);
      assertNear(hp, cappedHp, 0.6, "day 40 zombie max_health vs day 26", hpRaw);
      assertNear(lastNumber(atkRaw), 9, 0.3, "day 40 zombie attack_damage", atkRaw);
      return `hp=${hp} cap=${cappedHp}`;
    }, 60_000);

    await ctx.step("catch-up cuts mob damage only", async () => {
      const behindSet = await rcon("progress set fugubot1 0");
      const caughtSet = await rcon("progress set fugubot2 200000");
      if (!behindSet.includes("にした") || !caughtSet.includes("にした")) {
        throw new Error(`progress set: ${behindSet} | ${caughtSet}`);
      }
      await swing("fugubot1");
      await swing("fugubot2");
      const behindText = await rcon("progress fugubot1");
      const caughtText = await rcon("progress fugubot2");
      ctx.note(`behind: ${behindText}`);
      ctx.note(`caught: ${caughtText}`);
      if (!behindText.includes("モブから受けるダメージ -12.5%")) {
        throw new Error(`behind progress missing damage line: ${behindText}`);
      }
      if (caughtText.includes("モブから受けるダメージ")) {
        throw new Error(`caught-up progress still shows a damage cut: ${caughtText}`);
      }
      await summonZombie();
      const zombie = `@e[type=zombie,tag=${TAG},limit=1,sort=nearest]`;
      const behindMob = await hit("fugubot1", 8, "minecraft:mob_attack", zombie);
      const caughtMob = await hit("fugubot2", 8, "minecraft:mob_attack", zombie);
      if (!(behindMob.loss + 0.4 < caughtMob.loss)) {
        throw new Error(
          `mob hit behind ${behindMob.loss} should be lower than caught ${caughtMob.loss}`
        );
      }
      const behindFall = await hit("fugubot1", 8, "minecraft:fall");
      const caughtFall = await hit("fugubot2", 8, "minecraft:fall");
      assertNear(behindFall.loss, caughtFall.loss, 0.25, "fall damage matches", `${behindFall.loss} vs ${caughtFall.loss}`);
      const behindPlayer = await hit("fugubot1", 8, "minecraft:player_attack", "fugubot2");
      const caughtPlayer = await hit("fugubot2", 8, "minecraft:player_attack", "fugubot1");
      assertNear(
        behindPlayer.loss,
        caughtPlayer.loss,
        0.25,
        "player hit matches",
        `${behindPlayer.loss} vs ${caughtPlayer.loss}`
      );
      return `mob ${behindMob.loss}<${caughtMob.loss} fall ${behindFall.loss}=${caughtFall.loss}`;
    }, 90_000);
  } catch (err) {
    failure = err;
    throw err;
  } finally {
    const problems = [];
    try {
      await ctx.rcon.command(`kill @e[tag=${TAG}]`);
    } catch (err) {
      problems.push(`kill: ${err.message}`);
    }
    for (const name of Object.keys(originalXp)) {
      try {
        const back = strip(await ctx.rcon.command(`progress set ${name} ${originalXp[name]}`));
        ctx.note(`restore xp ${name}=${originalXp[name]}: ${back}`);
        if (!back.includes("にした")) problems.push(`xp ${name}: ${back}`);
      } catch (err) {
        problems.push(`xp ${name}: ${err.message}`);
      }
    }
    if (originalDay != null) {
      try {
        const restored = strip(await ctx.rcon.command(`difficulty setday ${originalDay}`));
        const status = strip(await ctx.rcon.command("difficulty status"));
        ctx.note(`restored setday: ${restored}`);
        ctx.note(`restored status: ${status}`);
        if (dayFromStatus(status) !== originalDay) problems.push(`day: ${status}`);
      } catch (err) {
        problems.push(`day: ${err.message}`);
      }
    }
    if (problems.length) {
      const msg = problems.join(" | ");
      if (failure) ctx.note(`RESTORE FAILED: ${msg}`);
      else throw new Error(msg);
    }
  }
}
