// B-121a: P1 unique-effect fixes.
// Verifies trap bleed, mark glowing, ult kill cooldown refund, rain duration,
// and backstep cooldown. All mobs are NoAI and cleaned up at the end.

const BOT = "fugubot1";
const STEP = 20_000;

function number(reply) {
  const match = /:\s*(-?[0-9]+(?:\.[0-9]+)?)f?/.exec(String(reply ?? ""));
  return match ? Number(match[1]) : NaN;
}

async function rcon(ctx, command) {
  return String(await ctx.rcon.command(command));
}

async function chat(ctx, bot, command, predicate, timeoutMs = 8_000) {
  const heard = ctx.bots.waitMessage(bot, predicate, timeoutMs);
  bot.chat(command);
  return heard;
}

async function health(ctx, tag) {
  return number(
    await rcon(
      ctx,
      `execute at ${BOT} run data get entity @e[tag=${tag},limit=1] Health`
    )
  );
}

async function summon(ctx, type, x, y, z, tag) {
  const reply = await rcon(
    ctx,
    `summon minecraft:${type} ${x} ${y} ${z} {NoAI:1b,Silent:1b,PersistenceRequired:1b,Tags:["${tag}"]}`
  );
  if (/Could not|Unknown|Incorrect|error/i.test(reply)) {
    throw new Error(`summon ${type} failed: ${reply}`);
  }
  return reply;
}

async function killTag(ctx, tag) {
  await rcon(ctx, `execute at ${BOT} run kill @e[tag=${tag}]`);
}

export async function run(ctx) {
  let bot = null;
  let opped = false;
  try {
    await ctx.step(
      "join bot",
      async () => {
        bot = await ctx.bots.join(BOT, 90_000);
        return `${BOT} joined`;
      },
      120_000
    );

    await ctx.step(
      "prepare hunter",
      async () => {
        opped = true;
        await rcon(ctx, `op ${BOT}`);
        await rcon(ctx, `gamemode survival ${BOT}`);
        await rcon(ctx, `forceload add 9990 9990 10010 10010`);
        await rcon(ctx, `fill 9990 149 9990 10010 149 10010 minecraft:stone`);
        await rcon(ctx, `tp ${BOT} 10000.5 150 10000.5 0 0`);
        await rcon(ctx, `effect clear ${BOT}`);
        await rcon(ctx, `effect give ${BOT} resistance 300 4 true`);
        await rcon(ctx, `effect give ${BOT} regeneration 300 2 true`);
        await rcon(ctx, `give ${BOT} minecraft:crossbow`);
        await rcon(ctx, `execute at ${BOT} run kill @e[type=!player,distance=..30]`);
        const message = await chat(
          ctx,
          bot,
          "/class hunter",
          (text) => text.includes("戦闘ジョブ") || text.includes("ハンター"),
          10_000
        );
        const soulMessage = await chat(
          ctx,
          bot,
          "/elite souls 100",
          (text) => text.includes("ソウル"),
          10_000
        );
        return `${message} / ${soulMessage}`;
      },
      60_000
    );

    await ctx.step(
      "give and bind skills",
      async () => {
        // Remove the starter copies so each skill has exactly one item.
        await rcon(ctx, `clear ${BOT} minecraft:paper`);
        await rcon(ctx, `clear ${BOT} minecraft:nether_star`);
        const gifts = [
          "hunter_rapid 1 common nostats",
          "hunter_trap 1 common nostats",
          "hunter_mark 1 rare nostats",
          "hunter_ult 1 legendary nostats",
          "hunter_rain 1 epic nostats",
          "hunter_backstep 1 legendary nostats",
        ];
        for (const gift of gifts) {
          const reply = await chat(
            ctx,
            bot,
            `/elite give ${gift}`,
            (text) => text.includes("付与") || text.includes("失敗") || text.includes("未知"),
            10_000
          );
          if (!reply.includes("付与")) throw new Error(`elite give ${gift}: ${reply}`);
          await ctx.sleep(1_000);
        }
        for (const [slot, skill] of [
          [1, "hunter_rapid"],
          [2, "hunter_trap"],
          [3, "hunter_mark"],
          [4, "hunter_ult"],
          [5, "hunter_rain"],
          [6, "hunter_backstep"],
        ]) {
          const reply = await chat(
            ctx,
            bot,
            `/loadout set ${slot} ${skill}`,
            (text) => text.includes("スロット") || text.includes("持っていません"),
            10_000
          );
          if (!reply.includes("スロット")) throw new Error(`loadout set ${slot}: ${reply}`);
          await ctx.sleep(1_000);
        }
        return "6 skills bound";
      },
      60_000
    );

    await ctx.step(
      "trap bleed",
      async () => {
        await summon(ctx, "ravager", 10000.5, 150, 10001.4, "fugu_bleed_mob");
        await rcon(
          ctx,
          `execute at ${BOT} run data merge entity @e[tag=fugu_bleed_mob,limit=1] {Health:100f}`
        );
        bot.chat("/fuguskill 2");
        await ctx.sleep(600);
        const before = await health(ctx, "fugu_bleed_mob");
        await ctx.sleep(3_000);
        const after = await health(ctx, "fugu_bleed_mob");
        if (!Number.isFinite(before) || !Number.isFinite(after)) {
          throw new Error(`trap health parse before=${before} after=${after}`);
        }
        if (before - after < 2.0) {
          throw new Error(`trap bleed too small: ${before} -> ${after}`);
        }
        await killTag(ctx, "fugu_bleed_mob");
        return `bleed ${before.toFixed(1)} -> ${after.toFixed(1)}`;
      },
      45_000
    );

    await ctx.step(
      "mark glowing",
      async () => {
        await summon(ctx, "ravager", 10000.5, 150, 10001.4, "fugu_mark_mob");
        bot.chat("/fuguskill 3");
        await ctx.sleep(600);
        const glowing = await rcon(
          ctx,
          `execute at ${BOT} run data get entity @e[tag=fugu_mark_mob,limit=1] active_effects[{id:"minecraft:glowing"}].duration`
        );
        if (!/[0-9]+/.test(glowing)) {
          throw new Error(`mark glowing missing: ${glowing}`);
        }
        await killTag(ctx, "fugu_mark_mob");
        return `glowing=${glowing.trim()}`;
      },
      30_000
    );

    await ctx.step(
      "ult kill cooldown",
      async () => {
        for (const [index, z] of [3, 4, 5].entries()) {
          await summon(ctx, "zombie", 10000.5, 150, 10000.5 + z, `fugu_ult_${index}`);
        }
        for (let index = 0; index < 3; index += 1) {
          await rcon(
            ctx,
            `execute at ${BOT} run data merge entity @e[tag=fugu_ult_${index},limit=1] {Health:1f}`
          );
        }
        bot.chat("/fuguskill 4");
        await ctx.sleep(900);
        const cd = await chat(
          ctx,
          bot,
          "/elite cd hunter_ult",
          (text) => text.includes("CD"),
          8_000
        );
        const seconds = Number((/CD\s+([0-9.]+)s/.exec(cd) || [])[1]);
        if (!Number.isFinite(seconds) || seconds < 45 || seconds > 70) {
          throw new Error(`ult cooldown not refunded: ${cd}`);
        }
        for (let index = 0; index < 3; index += 1) {
          await killTag(ctx, `fugu_ult_${index}`);
        }
        return `ult cooldown=${seconds}s`;
      },
      45_000
    );

    await ctx.step(
      "rain duration",
      async () => {
        await summon(ctx, "ravager", 10000.5, 150, 10003.5, "fugu_rain_mob");
        bot.chat("/fuguskill 5");
        await ctx.sleep(1_200);
        const first = await health(ctx, "fugu_rain_mob");
        await ctx.sleep(4_000);
        const second = await health(ctx, "fugu_rain_mob");
        await ctx.sleep(2_800);
        const third = await health(ctx, "fugu_rain_mob");
        await ctx.sleep(1_500);
        const fourth = await health(ctx, "fugu_rain_mob");
        if (![first, second, third, fourth].every(Number.isFinite)) {
          throw new Error(`rain health parse ${first}/${second}/${third}/${fourth}`);
        }
        if (!(first > second)) {
          throw new Error(`rain did not damage: ${first} -> ${second}`);
        }
        if (Math.abs(third - fourth) > 0.01) {
          throw new Error(`rain did not stop: ${third} -> ${fourth}`);
        }
        await killTag(ctx, "fugu_rain_mob");
        return `rain ${first.toFixed(1)} -> ${second.toFixed(1)} -> ${third.toFixed(1)} -> ${fourth.toFixed(1)}`;
      },
      45_000
    );

    await ctx.step(
      "backstep cooldown",
      async () => {
        bot.chat("/fuguskill 6");
        await ctx.sleep(400);
        const cd = await chat(
          ctx,
          bot,
          "/elite cd hunter_backstep",
          (text) => text.includes("CD"),
          8_000
        );
        const seconds = Number((/CD\s+([0-9.]+)s/.exec(cd) || [])[1]);
        if (!Number.isFinite(seconds) || seconds < 3 || seconds > 7) {
          throw new Error(`backstep cooldown: ${cd}`);
        }
        return `backstep cooldown=${seconds}s`;
      },
      30_000
    );

    await ctx.step(
      "cleanup",
      async () => {
        await rcon(ctx, `execute at ${BOT} run kill @e[type=!player,distance=..30]`);
        await rcon(ctx, `deop ${BOT}`);
        opped = false;
        return "mobs cleared";
      },
      30_000
    );
  } finally {
    if (opped) {
      try {
        await rcon(ctx, `deop ${BOT}`);
      } catch {
        // harness cleanup also deops
      }
    }
  }
}
