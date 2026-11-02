// Two-player participation split for naturally-spawned buffed crazy mobs.
// fugubot1 spawns a test crazy mob, both bots damage it once, then RCON kills it.
// Both bots must receive "[Combat] 参加報酬: コイン ...".
//
// Damage is applied with /damage ... by <player> so the plugin sees an
// EntityDamageByEntityEvent with the bot as the damager (same as a real hit).
// This avoids relying on mineflayer's 26.1 attack packet through Via.

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const HIT = 8;
const TEST_TAG = "fugu_test_mob";
const MOB = `@e[tag=${TEST_TAG},limit=1]`;
const NEAREST = "@e[tag=fugu_combat_crazy_elite,limit=1,sort=nearest,distance=..5]";

function healthOf(reply) {
  const match = /:\s*([0-9]+(?:\.[0-9]+)?)f?/.exec(String(reply ?? ""));
  return match ? Number(match[1]) : NaN;
}

async function health(ctx, at) {
  return healthOf(
    await ctx.rcon.command(`execute at ${at} run data get entity ${MOB} Health`)
  );
}

async function damage(ctx, by) {
  return ctx.rcon.command(
    `execute at ${BOT1} run damage ${MOB} ${HIT} minecraft:player_attack by ${by}`
  );
}

export async function run(ctx) {
  let bot1 = null;
  let bot2 = null;
  let opped = false;
  let coin1 = null;
  let coin2 = null;
  try {
    await ctx.step(
      "join fugubot1 / fugubot2",
      async () => {
        bot1 = await ctx.bots.join(BOT1, 90_000);
        bot2 = await ctx.bots.join(BOT2, 90_000);
        return `${BOT1} + ${BOT2} joined`;
      },
      150_000
    );

    await ctx.step(
      "prepare test spot",
      async () => {
        // A dedicated platform far from spawn: no other crazy mobs nearby.
        await ctx.rcon.command("forceload add 9990 9990 10010 10010");
        await ctx.rcon.command("fill 9990 149 9990 10010 149 10010 minecraft:stone");
        for (const name of [BOT1, BOT2]) {
          await ctx.rcon.command(`gamemode survival ${name}`);
          await ctx.rcon.command(`effect give ${name} resistance 180 4 true`);
          await ctx.rcon.command(`effect give ${name} regeneration 180 2 true`);
          await ctx.rcon.command(`effect give ${name} fire_resistance 180 0 true`);
        }
        await ctx.rcon.command(`tp ${BOT1} 10000 150 10000`);
        await ctx.rcon.command(`tp ${BOT2} 10002 150 10000`);
        await ctx.rcon.command(
          `execute at ${BOT1} run kill @e[type=!player,distance=..20]`
        );
        return "platform + survival + tp";
      },
      60_000
    );

    await ctx.step(
      "spawn buffed crazy mob",
      async () => {
        opped = true;
        await ctx.rcon.command(`op ${BOT1}`);
        const heard = ctx.bots.waitMessage(
          bot1,
          (text) => text.includes("イカれモブ"),
          20_000
        );
        bot1.chat("/elite spawn");
        const message = await heard;
        if (!message.includes("強化")) {
          throw new Error(`not buffed: ${message}`);
        }
        await ctx.rcon.command(
          `execute at ${BOT1} run tag ${NEAREST} add ${TEST_TAG}`
        );
        return message;
      },
      40_000
    );

    await ctx.step(
      "freeze mob (NoAI)",
      async () => {
        return ctx.rcon.command(
          `execute at ${BOT1} run data merge entity ${MOB} {NoAI:1b}`
        );
      },
      20_000
    );

    await ctx.step(
      "arm coin waits",
      async () => {
        coin1 = ctx.bots.waitMessage(
          bot1,
          (text) => text.includes("参加報酬"),
          30_000
        );
        coin2 = ctx.bots.waitMessage(
          bot2,
          (text) => text.includes("参加報酬"),
          30_000
        );
        return "armed";
      },
      10_000
    );

    await ctx.step(
      "fugubot1 damages mob",
      async () => {
        const before = await health(ctx, BOT1);
        const reply = await damage(ctx, BOT1);
        await ctx.sleep(1_300);
        const after = await health(ctx, BOT1);
        ctx.note(`${BOT1} damage before=${before} after=${after} reply=${reply}`);
        return `health ${before} -> ${after}`;
      },
      30_000
    );

    await ctx.step(
      "fugubot2 damages mob",
      async () => {
        const before = await health(ctx, BOT1);
        const reply = await damage(ctx, BOT2);
        await ctx.sleep(1_300);
        const after = await health(ctx, BOT1);
        ctx.note(`${BOT2} damage before=${before} after=${after} reply=${reply}`);
        return `health ${before} -> ${after}`;
      },
      30_000
    );

    await ctx.step(
      "kill and both get coins",
      async () => {
        try {
          await ctx.rcon.command(`execute at ${BOT1} run kill ${MOB}`);
        } catch (err) {
          ctx.note(`kill reply: ${err.message}`);
        }
        const [message1, message2] = await Promise.all([coin1, coin2]);
        if (!message1.includes("コイン") || !message2.includes("コイン")) {
          throw new Error(`coin missing: ${message1} / ${message2}`);
        }
        ctx.note(`${BOT1}: ${message1}`);
        ctx.note(`${BOT2}: ${message2}`);
        return `${message1} | ${message2}`;
      },
      45_000
    );

    await ctx.step(
      "no new fugu/via errors",
      async () => {
        const scan = ctx.log.scanErrors();
        if (scan.fuguOrViaCount > 0) {
          throw new Error(
            scan.lines
              .filter((line) => line.fuguOrVia)
              .slice(0, 3)
              .map((line) => line.text)
              .join(" || ")
          );
        }
        return `newErrorCount=${scan.total} fuguVia=0`;
      },
      10_000
    );
  } finally {
    try {
      await ctx.rcon.command(`kill ${MOB}`);
    } catch (err) {
      ctx.note(`cleanup mob failed: ${err.message}`);
    }
    try {
      await ctx.rcon.command("forceload remove 9990 9990 10010 10010");
    } catch (err) {
      ctx.note(`forceload cleanup failed: ${err.message}`);
    }
    if (opped) {
      try {
        await ctx.rcon.command(`deop ${BOT1}`);
      } catch (err) {
        ctx.note(`deop ${BOT1} failed: ${err.message}`);
      }
    }
  }
}

export const budgetMs = 4 * 60 * 1000;
