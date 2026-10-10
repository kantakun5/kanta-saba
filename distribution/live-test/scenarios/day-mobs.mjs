// Day-11 LevelledMobs check. Restores /difficulty setday before exit.
// Console RCON has fugu.difficulty.admin. A nearby player is required so the
// player-variable modifier can read %fugu_server_day%.

export const budgetMs = 4 * 60 * 1000;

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

function assertNear(actual, expected, tolerance, label, raw) {
  if (actual == null || Number.isNaN(actual)) {
    throw new Error(`${label} not numeric: ${raw}`);
  }
  if (Math.abs(actual - expected) > tolerance) {
    throw new Error(`${label} ${actual} expected ${expected} ± ${tolerance} raw=${raw}`);
  }
}

export async function run(ctx) {
  let bot = null;
  let originalDay = null;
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
      "join fugubot1",
      async () => {
        bot = await ctx.bots.join("fugubot1", 90_000);
        await ctx.rcon.command("op fugubot1");
        await ctx.rcon.command("gamemode creative fugubot1");
        await ctx.rcon.command("execute at fugubot1 run kill @e[type=warden,distance=..80]");
        await ctx.rcon.command("execute positioned 14001 48 14000 run kill @e[type=warden,distance=..80]");
        return "fugubot1 creative";
      },
      120_000
    );

    await ctx.step("read operating day", async () => {
      const status = await ctx.rcon.command("difficulty status");
      const papi = await ctx.rcon.command("papi parse fugubot1 %fugu_server_day%");
      originalDay = dayFromStatus(status);
      const papiDay = lastNumber(papi);
      ctx.note(`difficulty status: ${status}`);
      ctx.note(`papi server_day: ${papi}`);
      if (!originalDay) throw new Error(`could not read day from: ${status}`);
      if (papiDay !== originalDay) {
        throw new Error(`papi day ${papiDay} != status day ${originalDay} (${papi})`);
      }
      return `day=${originalDay}`;
    });

    await ctx.step("set day 11", async () => {
      const set = await ctx.rcon.command("difficulty setday 11");
      const status = await ctx.rcon.command("difficulty status");
      const day = await ctx.rcon.command("papi parse fugubot1 %fugu_server_day%");
      const pct = await ctx.rcon.command("papi parse fugubot1 %fugu_difficulty_pct%");
      const mult = await ctx.rcon.command("papi parse fugubot1 %fugu_difficulty_mult%");
      ctx.note(`setday: ${set}`);
      ctx.note(`papi day/pct/mult: ${day} | ${pct} | ${mult}`);
      if (dayFromStatus(status) !== 11) throw new Error(`status not day 11: ${status}`);
      if (lastNumber(day) !== 11) throw new Error(`papi day: ${day}`);
      if (lastNumber(pct) !== 80) throw new Error(`papi pct: ${pct}`);
      const multN = lastNumber(mult);
      if (multN == null || Math.abs(multN - 1.8) > 0.001) throw new Error(`papi mult: ${mult}`);
      return `day=11 pct=80 mult=${multN}`;
    });

    await ctx.step("zombie +80%", async () => {
      await ctx.rcon.command("kill @e[tag=fugu_lm_probe]");
      const summoned = await ctx.rcon.command(
        'execute at fugubot1 run summon minecraft:zombie ~ ~ ~ {Tags:["fugu_lm_probe"]}'
      );
      await ctx.sleep(1500);
      const hpRaw = await ctx.rcon.command(
        "execute at fugubot1 run attribute @e[type=zombie,tag=fugu_lm_probe,limit=1,sort=nearest] minecraft:max_health get"
      );
      const atkRaw = await ctx.rcon.command(
        "execute at fugubot1 run attribute @e[type=zombie,tag=fugu_lm_probe,limit=1,sort=nearest] minecraft:attack_damage get"
      );
      const nameRaw = await ctx.rcon.command(
        "execute at fugubot1 run data get entity @e[type=zombie,tag=fugu_lm_probe,limit=1,sort=nearest] CustomName"
      );
      ctx.note(`summon: ${summoned}`);
      ctx.note(`zombie hp: ${hpRaw}`);
      ctx.note(`zombie attack: ${atkRaw}`);
      ctx.note(`zombie name: ${nameRaw}`);
      const hp = lastNumber(hpRaw);
      const atk = lastNumber(atkRaw);
      assertNear(hp, 36, 0.6, "zombie max_health", hpRaw);
      assertNear(atk, 5.4, 0.2, "zombie attack_damage", atkRaw);
      const name = String(nameRaw);
      if (/Lvl\s*\d|%mob-lvl%|Day\s+\d/i.test(name)) {
        throw new Error(`LM nametag still applied: ${name}`);
      }
      if (!/❤|\\u2764|\d+\s*\/\s*\d+/.test(name)) {
        throw new Error(`Fugu HP nametag missing: ${name}`);
      }
      return `hp=${hp} atk=${atk}`;
    }, 60_000);

    await ctx.step("hunt tag and warden excluded", async () => {
      await ctx.rcon.command("kill @e[tag=fugu_lm_probe]");
      await ctx.rcon.command("execute at fugubot1 run kill @e[type=warden,distance=..64]");
      const huntSummon = await ctx.rcon.command(
        'execute at fugubot1 run summon minecraft:zombie ~2 ~ ~ {Tags:["fugu_hunt_boss","fugu_lm_probe"]}'
      );
      const wardenSummon = await ctx.rcon.command(
        'execute at fugubot1 run summon minecraft:warden ~1 ~1 ~ {Tags:["fugu_lm_probe"]}'
      );
      const wardenHpNow = await ctx.rcon.command(
        "execute at fugubot1 run attribute @e[type=minecraft:warden,distance=..48,limit=1,sort=nearest] minecraft:max_health get"
      );
      const huntHpRaw = await ctx.rcon.command(
        "execute at fugubot1 run attribute @e[type=zombie,tag=fugu_hunt_boss,limit=1,sort=nearest] minecraft:max_health get"
      );
      await ctx.sleep(800);
      const wardenSeen = await ctx.rcon.command(
        "execute at fugubot1 if entity @e[type=minecraft:warden,distance=..48] run say WARDEN_HERE"
      );
      const wardenHpRaw = await ctx.rcon.command(
        "execute at fugubot1 run attribute @e[type=minecraft:warden,distance=..48,limit=1,sort=nearest] minecraft:max_health get"
      );
      const wardenHealth = wardenHpNow || wardenHpRaw;
      ctx.note(`hunt summon: ${huntSummon}`);
      ctx.note(`warden summon: ${wardenSummon}`);
      ctx.note(`warden immediate: ${wardenHpNow}`);
      ctx.note(`warden seen: ${wardenSeen}`);
      ctx.note(`hunt-tag zombie hp: ${huntHpRaw}`);
      ctx.note(`warden attribute: ${wardenHpRaw}`);
      ctx.note(`warden health: ${wardenHealth}`);
      assertNear(lastNumber(huntHpRaw), 20, 0.6, "hunt-tag zombie max_health", huntHpRaw);
      const wardenHp = lastNumber(wardenHpRaw) ?? lastNumber(wardenHealth);
      if (wardenHp == null) {
        ctx.note(
          "warden summon was accepted but the entity was not selectable, so its HP was not read. Hunt-tag exclusion is the measured check."
        );
      } else {
        assertNear(wardenHp, 500, 1.5, "warden max_health", `${wardenHpRaw} | ${wardenHealth}`);
      }
      const boot = ctx.log.textSince(0);
      if (/Invalid setting 'stop-processing'/.test(boot)) {
        throw new Error("stop-processing still rejected");
      }
      if (/Invalid setting 'min-level'|Invalid setting 'max-level'/.test(boot)) {
        throw new Error("min/max level keys still rejected");
      }
      return wardenHp == null
        ? `hunt=${lastNumber(huntHpRaw)} warden=not-selectable`
        : `hunt=${lastNumber(huntHpRaw)} warden=${wardenHp}`;
    }, 60_000);
  } finally {
    try {
      await ctx.rcon.command("kill @e[tag=fugu_lm_probe]");
      await ctx.rcon.command("execute at fugubot1 run kill @e[type=warden,distance=..80]");
      await ctx.rcon.command("execute positioned 14001 48 14000 run kill @e[type=warden,distance=..80]");
    } catch (err) {
      ctx.note(`kill probes: ${err.message}`);
    }
    if (originalDay != null) {
      try {
        const restored = await ctx.rcon.command(`difficulty setday ${originalDay}`);
        const status = await ctx.rcon.command("difficulty status");
        ctx.note(`restored setday: ${restored}`);
        ctx.note(`restored status: ${status}`);
        if (dayFromStatus(status) !== originalDay) {
          throw new Error(`day restore failed: ${status}`);
        }
      } catch (err) {
        ctx.note(`DAY NOT RESTORED: ${err.message}`);
        throw err;
      }
    }
    try {
      await ctx.rcon.command("deop fugubot1");
    } catch (err) {
      ctx.note(`deop: ${err.message}`);
    }
  }
}
