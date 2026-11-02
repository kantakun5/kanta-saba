// B-110c-2 probe: BetterModel model loading and command syntax.
// One bot joins (to trigger the resource pack), then console commands inspect keys.

export const budgetMs = 4 * 60 * 1000;

function strip(text) {
  return String(text ?? "").replace(/§./g, "");
}

export async function run(ctx) {
  let bot = null;
  try {
    await ctx.step(
      "join",
      async () => {
        bot = await ctx.bots.join("fugubot1", 90_000);
        bot.physicsEnabled = false;
        return "fugubot1 joined";
      },
      120_000
    );

    await ctx.step(
      "bettermodel commands",
      async () => {
        const version = strip(await ctx.rcon.command("bettermodel version"));
        const usage = strip(await ctx.rcon.command("bettermodel"));
        const reload = strip(await ctx.rcon.command("bettermodel reload"));
        await ctx.sleep(3_000);
        const models = strip(await ctx.rcon.command("fuguvillager models"));
        ctx.note(`version=${version.slice(0, 300)}`);
        ctx.note(`usage=${usage.slice(0, 700)}`);
        ctx.note(`reload=${reload.slice(0, 300)}`);
        ctx.note(`models=${models.slice(0, 700)}`);
        return `version=${version.slice(0, 100)} usage=${usage.slice(0, 200)} models=${models.slice(0, 300)}`;
      },
      60_000
    );
  } finally {
    if (bot) {
      try {
        await ctx.rcon.command("deop fugubot1");
      } catch (err) {
        ctx.note(`deop: ${err.message}`);
      }
    }
  }
}
