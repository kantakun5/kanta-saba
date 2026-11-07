// B-121b: new Hunter skills (net + blast).
// Verifies cone slow/root, blast AoE, burning, and the second explosion.

const BOT = "fugubot1";

function number(reply) {
  const match = /:\s*(-?[0-9]+(?:\.[0-9]+)?)f?/.exec(String(reply ?? ""));
  return match ? Number(match[1]) : NaN;
}

async function rcon(ctx, command) {
  return String(await ctx.rcon.command(command));
}

async function chat(ctx, bot, command, predicate, timeoutMs = 10_000) {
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

async function effectAmplifier(ctx, tag, effect) {
  const reply = await rcon(
    ctx,
    `execute at ${BOT} run data get entity @e[tag=${tag},limit=1] active_effects[{id:"minecraft:${effect}"}].amplifier`
  );
  return number(reply);
}

async function fireTicks(ctx, tag) {
  return number(
    await rcon(ctx, `execute at ${BOT} run data get entity @e[tag=${tag},limit=1] Fire`)
  );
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
          (text) => text.includes("戦闘ジョブ") || text.includes("ハンター")
        );
        const soulMessage = await chat(
          ctx,
          bot,
          "/elite souls 100",
          (text) => text.includes("ソウル")
        );
        return `${message} / ${soulMessage}`;
      },
      60_000
    );

    await ctx.step(
      "give and bind new skills",
      async () => {
        await rcon(ctx, `clear ${BOT} minecraft:paper`);
        await rcon(ctx, `clear ${BOT} minecraft:nether_star`);
        for (const gift of [
          "hunter_net 1 legendary nostats",
          "hunter_blast 1 legendary nostats",
        ]) {
          const reply = await chat(
            ctx,
            bot,
            `/elite give ${gift}`,
            (text) => text.includes("付与") || text.includes("失敗") || text.includes("未知")
          );
          if (!reply.includes("付与")) throw new Error(`elite give ${gift}: ${reply}`);
          await ctx.sleep(1_000);
        }
        for (const [slot, skill] of [
          [5, "hunter_net"],
          [6, "hunter_blast"],
        ]) {
          const reply = await chat(
            ctx,
            bot,
            `/loadout set ${slot} ${skill}`,
            (text) => text.includes("スロット") || text.includes("持っていません")
          );
          if (!reply.includes("スロット")) throw new Error(`loadout set ${slot}: ${reply}`);
          await ctx.sleep(1_000);
        }
        return "net + blast bound";
      },
      60_000
    );

    await ctx.step(
      "net cone and root",
      async () => {
        await summon(ctx, "ravager", 10000.5, 150, 10003.5, "fugu_net_mob");
        await rcon(
          ctx,
          `execute at ${BOT} run data merge entity @e[tag=fugu_net_mob,limit=1] {Health:100f}`
        );
        bot.chat("/fuguskill 5");
        await ctx.sleep(500);
        const damaged = await health(ctx, "fugu_net_mob");
        const root = await effectAmplifier(ctx, "fugu_net_mob", "slowness");
        if (!Number.isFinite(damaged) || damaged >= 100.0) {
          throw new Error(`net did not damage: ${damaged}`);
        }
        if (!Number.isFinite(root) || root < 90) {
          throw new Error(`net root missing: amplifier=${root}`);
        }
        await ctx.sleep(2_200);
        const slow = await effectAmplifier(ctx, "fugu_net_mob", "slowness");
        if (!Number.isFinite(slow) || slow < 2) {
          throw new Error(`net slow missing: amplifier=${slow}`);
        }
        await killTag(ctx, "fugu_net_mob");
        return `net health=${damaged.toFixed(1)} rootAmp=${root} slowAmp=${slow}`;
      },
      45_000
    );

    await ctx.step(
      "blast aoe burn and double",
      async () => {
        await summon(ctx, "ravager", 10000.5, 150, 10003.5, "fugu_blast_primary");
        await summon(ctx, "zombie", 10001.5, 150, 10004.5, "fugu_blast_aoe");
        await rcon(
          ctx,
          `execute at ${BOT} run data merge entity @e[tag=fugu_blast_primary,limit=1] {Health:100f}`
        );
        await rcon(
          ctx,
          `execute at ${BOT} run data merge entity @e[tag=fugu_blast_aoe,limit=1] {Health:20f}`
        );
        bot.chat("/fuguskill 6");
        await ctx.sleep(250);
        const primary1 = await health(ctx, "fugu_blast_primary");
        const aoe1 = await health(ctx, "fugu_blast_aoe");
        const fire1 = await fireTicks(ctx, "fugu_blast_primary");
        if (!Number.isFinite(primary1) || primary1 >= 100.0) {
          throw new Error(`blast primary miss: ${primary1}`);
        }
        if (!Number.isFinite(aoe1) || aoe1 >= 20.0) {
          throw new Error(`blast aoe miss: ${aoe1}`);
        }
        if (!Number.isFinite(fire1) || fire1 <= 0) {
          throw new Error(`blast burn missing: Fire=${fire1}`);
        }
        await ctx.sleep(800);
        const primary2 = await health(ctx, "fugu_blast_primary");
        if (!Number.isFinite(primary2) || primary2 >= primary1) {
          throw new Error(`blast double miss: ${primary1} -> ${primary2}`);
        }
        await killTag(ctx, "fugu_blast_primary");
        await killTag(ctx, "fugu_blast_aoe");
        return `blast ${primary1.toFixed(1)} -> ${primary2.toFixed(1)}, aoe=${aoe1.toFixed(1)}, fire=${fire1}`;
      },
      45_000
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
