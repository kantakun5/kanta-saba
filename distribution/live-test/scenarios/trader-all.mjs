// B-110c-2 / B-142: spawn all nine fixed traders (8 BetterModel + general) and verify.
// One bot joins so BetterModel finishes loading its models.

export const budgetMs = 4 * 60 * 1000;

const BM_IDS = [
  "weapons",
  "armor",
  "food",
  "potion",
  "ores",
  "magic",
  "blocks",
  "blackmarket",
];
const ALL_IDS = [...BM_IDS, "general"];

function strip(text) {
  return String(text ?? "").replace(/§./g, "");
}

export async function run(ctx) {
  let bot = null;
  const platform = { x1: 32100, y: 199, z1: 32100, x2: 32118, z2: 32103 };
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
        const listReply = strip(await ctx.rcon.command("fuguvillager traders"));
        if (!listReply.includes("固有トレーダー 9人")) {
          throw new Error(`expected 9 fixed traders, got: ${listReply}`);
        }
        const lines = [];
        for (let i = 0; i < ALL_IDS.length; i += 1) {
          const id = ALL_IDS[i];
          const x = platform.x1 + 1 + i * 2;
          const expectBm = BM_IDS.includes(id);
          const attached = expectBm
            ? ctx.log.waitFor(new RegExp(`BetterModel attached model=${id} `), 15_000)
            : null;
          const spawned = strip(
            await ctx.rcon.command(
              `fuguvillager spawn ${id} world ${x} ${platform.y + 1} ${platform.z1 + 1}`
            )
          );
          if (!spawned.includes("スポーンしました")) {
            throw new Error(`${id} spawn failed: ${spawned}`);
          }
          if (attached) await attached;
          lines.push(`${id}@${x}`);
        }
        return `spawned ${lines.length} (BM=${BM_IDS.length}): ${lines.join(", ")}`;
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
