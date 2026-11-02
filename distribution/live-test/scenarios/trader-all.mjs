// B-110c-2: spawn all eight fixed traders and wait for each BetterModel attach log.
// One bot joins so BetterModel finishes loading its models.

export const budgetMs = 4 * 60 * 1000;

const IDS = [
  "weapons",
  "armor",
  "food",
  "potion",
  "ores",
  "magic",
  "blocks",
  "blackmarket",
];

function strip(text) {
  return String(text ?? "").replace(/§./g, "");
}

export async function run(ctx) {
  let bot = null;
  const platform = { x1: 32100, y: 199, z1: 32100, x2: 32116, z2: 32103 };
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
      "build platform and clear old traders",
      async () => {
        await ctx.rcon.command(
          `execute in minecraft:overworld run forceload add ${platform.x1} ${platform.z1}`
        );
        await ctx.sleep(400);
        await ctx.rcon.command(
          `execute in minecraft:overworld run fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:stone`
        );
        await ctx.rcon.command(
          `execute in minecraft:overworld positioned ${platform.x1 + 8} ${platform.y + 1} ${platform.z1 + 1} run kill @e[type=minecraft:villager,distance=..48]`
        );
        await ctx.sleep(1_000);
        return "platform ready; old traders within 48 blocks removed";
      },
      60_000
    );

    await ctx.step(
      "spawn all traders and wait for BetterModel",
      async () => {
        const lines = [];
        for (let i = 0; i < IDS.length; i += 1) {
          const id = IDS[i];
          const x = platform.x1 + 1 + i * 2;
          const attached = ctx.log.waitFor(
            new RegExp(`BetterModel attached model=${id} `),
            15_000
          );
          const spawned = strip(
            await ctx.rcon.command(
              `fuguvillager spawn ${id} world ${x} ${platform.y + 1} ${platform.z1 + 1}`
            )
          );
          if (!spawned.includes("スポーンしました")) {
            throw new Error(`${id} spawn failed: ${spawned}`);
          }
          await attached;
          lines.push(`${id}@${x}`);
        }
        return `attached ${lines.length}: ${lines.join(", ")}`;
      },
      120_000
    );

    await ctx.step(
      "cleanup",
      async () => {
        await ctx.rcon.command(
          `execute in minecraft:overworld positioned ${platform.x1 + 8} ${platform.y + 1} ${platform.z1 + 1} run kill @e[type=minecraft:villager,distance=..48]`
        );
        await ctx.rcon.command(
          `execute in minecraft:overworld run fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:air`
        );
        await ctx.rcon.command(
          `execute in minecraft:overworld run forceload remove ${platform.x1} ${platform.z1}`
        );
        return "traders and platform removed";
      },
      60_000
    );
  } finally {
    try {
      await ctx.rcon.command(
        `execute in minecraft:overworld positioned ${platform.x1 + 8} ${platform.y + 1} ${platform.z1 + 1} run kill @e[type=minecraft:villager,distance=..48]`
      );
      await ctx.rcon.command(
        `execute in minecraft:overworld run fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:air`
      );
      await ctx.rcon.command(
        `execute in minecraft:overworld run forceload remove ${platform.x1} ${platform.z1}`
      );
    } catch (err) {
      ctx.note(`finally cleanup: ${err.message}`);
    }
  }
}
