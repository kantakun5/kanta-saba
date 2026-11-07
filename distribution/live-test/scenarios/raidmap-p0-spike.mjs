// B-130 P0: void raid world, one module pair, daylight-sensor elevator.
// Screenshots are named by the scenario (raidmap-p0-spike).

const BOT = "fugubot1";

async function rcon(ctx, command) {
  return String(await ctx.rcon.command(command));
}

async function chat(ctx, bot, command, predicate, timeoutMs = 15_000) {
  const heard = ctx.bots.waitMessage(bot, predicate, timeoutMs);
  bot.chat(command);
  return heard;
}

function distance(a, b) {
  return Math.hypot(a.x - b.x, a.y - b.y, a.z - b.z);
}

export async function run(ctx) {
  let bot = null;
  let opped = false;
  let start = null;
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
      "enter raid prototype",
      async () => {
        opped = true;
        await rcon(ctx, `op ${BOT}`);
        await rcon(ctx, `gamemode survival ${BOT}`);
        await rcon(ctx, `effect clear ${BOT}`);
        await rcon(ctx, `effect give ${BOT} resistance 300 4 true`);
        start = bot.entity.position.clone();
        const reply = await chat(
          ctx,
          bot,
          "/raid test",
          (text) => text.includes("レイド") || text.includes("移動")
        );
        await ctx.sleep(1_500);
        if (!reply.includes("レイド")) throw new Error(`raid test: ${reply}`);
        const y = bot.entity.position.y;
        if (y < 60 || y > 70) throw new Error(`unexpected start y=${y}`);
        return `y=${y.toFixed(1)}`;
      },
      60_000
    );

    await ctx.step(
      "bottom room screenshot",
      async () => {
        await rcon(ctx, `execute as ${BOT} at @s run tp @s ~ ~ ~ 0 50`);
        await ctx.sleep(400);
        await ctx.shot(bot, "bottom-room");
        return "shot";
      },
      30_000
    );

    await ctx.step(
      "jump to upper floor",
      async () => {
        bot.setControlState("jump", true);
        await ctx.sleep(180);
        bot.setControlState("jump", false);
        await ctx.sleep(1_400);
        const y = bot.entity.position.y;
        if (y < 78) throw new Error(`jump did not reach upper floor y=${y}`);
        return `y=${y.toFixed(1)}`;
      },
      30_000
    );

    await ctx.step(
      "upper room screenshot",
      async () => {
        await rcon(ctx, `execute as ${BOT} at @s run tp @s ~ ~ ~ 0 50`);
        await ctx.sleep(400);
        await ctx.shot(bot, "upper-room");
        return "shot";
      },
      30_000
    );

    await ctx.step(
      "sneak to lower floor",
      async () => {
        bot.setControlState("sneak", true);
        await ctx.sleep(250);
        bot.setControlState("sneak", false);
        await ctx.sleep(1_400);
        const y = bot.entity.position.y;
        if (y > 70) throw new Error(`sneak did not return to lower floor y=${y}`);
        return `y=${y.toFixed(1)}`;
      },
      30_000
    );

    await ctx.step(
      "leave raid",
      async () => {
        const reply = await chat(
          ctx,
          bot,
          "/raid leave",
          (text) => text.includes("戻り") || text.includes("レイド")
        );
        await ctx.sleep(1_000);
        if (!reply.includes("戻り")) throw new Error(`raid leave: ${reply}`);
        if (start && distance(bot.entity.position, start) > 8) {
          throw new Error(
            `did not return to start: ${distance(bot.entity.position, start).toFixed(1)}`
          );
        }
        return `return distance=${start ? distance(bot.entity.position, start).toFixed(1) : "?"}`;
      },
      30_000
    );

    await ctx.step(
      "cleanup",
      async () => {
        await rcon(ctx, `deop ${BOT}`);
        opped = false;
        return "deop";
      },
      20_000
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
