import { createHunt } from "../lib/hunt-obs.mjs";

// B-110: only arena participants may receive support/rewards.
// fugubot1 / fugubot2 are inside the arena, fugubot3 stays outside.
// The outside bot uses /js1 but must not appear in the settlement.

export const budgetMs = 16 * 60 * 1000;

export async function run(ctx) {
  const hunt = createHunt(ctx);
  let bot1 = null;
  let bot2 = null;
  let bot3 = null;
  const seen = { bot1: [], bot2: [], bot3: [] };
  const listen = (key) => (message) => {
    seen[key].push(String(message ?? "").replace(/§./g, ""));
  };
  try {
    await ctx.step(
      "join three bots",
      async () => {
        bot1 = await hunt.joinBot("fugubot1");
        bot2 = await hunt.joinBot("fugubot2");
        bot3 = await hunt.joinBot("fugubot3");
        bot1.on("messagestr", listen("bot1"));
        bot2.on("messagestr", listen("bot2"));
        bot3.on("messagestr", listen("bot3"));
        return "fugubot1 fugubot2 fugubot3";
      },
      180_000
    );

    await ctx.step(
      "prepare arena and jobs",
      async () => {
        await hunt.rcon("difficulty easy");
        await hunt.rcon("hunt stop");
        for (const [bot, x, z] of [
          [bot1, 18000.5, 18000.5],
          [bot2, 18004.5, 18000.5],
          [bot3, 18000.5, 18060.5],
        ]) {
          await hunt.tpWorld(bot, x, 180, z);
          await hunt.heal(bot, false);
          await hunt.rcon(`effect give ${bot.username} minecraft:resistance 180 4 true`);
          await hunt.rcon(`effect give ${bot.username} minecraft:fire_resistance 180 0 true`);
        }
        await hunt.joinJob(bot1, "Hunter");
        await hunt.joinJob(bot2, "Crafter");
        await hunt.joinJob(bot3, "Crafter");
        await hunt.bind(bot2, "Crafter");
        await hunt.bind(bot3, "Crafter");
        return "2 inside + 1 outside; jobs ready";
      },
      180_000
    );

    await ctx.step(
      "start hunt with two arena participants",
      async () => {
        const before = await hunt.rcon("hunt status");
        ctx.note(`status before: ${before}`);
        const reply = await hunt.rcon("hunt start chogath");
        if (!reply.includes("開始") || !reply.includes("participants=2")) {
          throw new Error(`hunt start failed: ${reply}`);
        }
        const status = await hunt.rcon("hunt status");
        ctx.note(`status after: ${status}`);
        if (!status.includes("アリーナ=2人")) {
          throw new Error(`participant count mismatch: ${status}`);
        }
        await hunt.tpBoss(bot1, 4, 0);
        await hunt.tpBoss(bot2, -4, 0);
        return `${reply} | ${status}`;
      },
      60_000
    );

    await ctx.step(
      "outside bot is not pulled into the arena",
      async () => {
        await ctx.sleep(1_500);
        const pos = bot3.entity && bot3.entity.position;
        if (!pos) throw new Error("fugubot3 position unknown");
        const dist = Math.hypot(pos.x - 18000.5, pos.z - 18000.5);
        if (dist < 30) {
          throw new Error(`fugubot3 was pulled in: dist=${dist.toFixed(1)}`);
        }
        return `fugubot3 stays outside dist=${dist.toFixed(1)}`;
      },
      20_000
    );

    await ctx.step(
      "outside skill does not count",
      async () => {
        await hunt.say(bot3, "/js1");
        await ctx.sleep(800);
        return "fugubot3 used /js1 outside";
      },
      30_000
    );

    await ctx.step(
      "inside support counts",
      async () => {
        await hunt.say(bot2, "/js1");
        await ctx.sleep(800);
        return "fugubot2 used /js1 inside";
      },
      30_000
    );

    await ctx.step(
      "damage and defeat boss",
      async () => {
        for (let i = 0; i < 3; i += 1) {
          await hunt.rcon(
            "execute at fugubot1 run damage @e[tag=fugu_hunt_boss,limit=1,distance=..12] 10 minecraft:player_attack by fugubot1"
          );
          await ctx.sleep(1_200);
        }
        const reward1 = ctx.bots.waitMessage(bot1, (text) => text.includes("報酬: "), 30_000);
        const reward2 = ctx.bots.waitMessage(bot2, (text) => text.includes("報酬: "), 30_000);
        const damageMvp = ctx.bots.waitMessage(
          bot1,
          (text) => text.includes("ダメージMVP追加"),
          30_000
        );
        const supportMvp = ctx.bots.waitMessage(
          bot2,
          (text) => text.includes("支援MVP追加"),
          30_000
        );
        await hunt.rcon(
          "execute at fugubot1 run damage @e[tag=fugu_hunt_boss,limit=1,distance=..12] 1000 minecraft:player_attack by fugubot1"
        );
        const [r1, r2, dm, sm] = await Promise.all([reward1, reward2, damageMvp, supportMvp]);
        ctx.note(`reward1: ${r1}`);
        ctx.note(`reward2: ${r2}`);
        ctx.note(`damageMvp: ${dm}`);
        ctx.note(`supportMvp: ${sm}`);
        return `${r1} | ${r2} | ${dm} | ${sm}`;
      },
      90_000
    );

    await ctx.step(
      "outside bot gets no reward",
      async () => {
        await ctx.sleep(2_000);
        const rewards = seen.bot3.filter((text) => text.includes("報酬: "));
        if (rewards.length) {
          throw new Error(`fugubot3 got a reward: ${rewards.join(" || ")}`);
        }
        return "fugubot3 has no reward line";
      },
      20_000
    );
  } finally {
    try {
      await hunt.rcon("hunt stop");
    } catch (err) {
      ctx.note(`hunt stop cleanup failed: ${err.message}`);
    }
  }
}
