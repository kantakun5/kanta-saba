// B-130 P1: one-floor 3x4 module layout, entrance/exit, loot chests.
// Screenshots are named by the scenario (raidmap-p1-layout).

const BOT = "fugubot1";
const SEED = 12345;

async function rcon(ctx, command) {
  return String(await ctx.rcon.command(command));
}

async function chat(ctx, bot, command, predicate, timeoutMs = 15_000) {
  const heard = ctx.bots.waitMessage(bot, predicate, timeoutMs);
  bot.chat(command);
  return heard;
}

function field(line, key) {
  const match = new RegExp(`${key}=([^\\s]+)`).exec(String(line ?? ""));
  return match ? match[1] : null;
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
      "enter P1 layout",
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
          `/raid test ${SEED}`,
          (text) => text.includes("レイドP1") || text.includes("seed=")
        );
        await ctx.sleep(1_500);
        if (!reply.includes("レイドP1")) throw new Error(`raid test: ${reply}`);
        const state = await chat(
          ctx,
          bot,
          "/raid status",
          (text) => text.includes("modules=")
        );
        if (field(state, "modules") !== "12") {
          throw new Error(`module count: ${state}`);
        }
        if (field(state, "seed") !== String(SEED)) {
          throw new Error(`seed: ${state}`);
        }
        if (Number(field(state, "chests")) < 1) {
          throw new Error(`no chests: ${state}`);
        }
        return state;
      },
      60_000
    );

    await ctx.step(
      "read map and find chest",
      async () => {
        const lines = [];
        const listener = (text) => {
          const clean = String(text ?? "").replace(/§./g, "").trim();
          if (
            clean.includes("seed=") ||
            clean.includes("cell=") ||
            clean.includes("chest=")
          ) {
            lines.push(clean);
          }
        };
        bot.on("messagestr", listener);
        bot.chat("/raid map");
        await ctx.sleep(1_500);
        bot.removeListener("messagestr", listener);
        if (lines.length < 12) throw new Error(`map lines=${lines.length}`);
        const chestLine = lines.find((line) => line.includes("chest="));
        if (!chestLine) throw new Error("no chest line in map");
        const [cx, cy, cz] = field(chestLine, "chest").split(",").map(Number);
        if (![cx, cy, cz].every(Number.isFinite)) {
          throw new Error(`bad chest line: ${chestLine}`);
        }
        return `chest=${cx},${cy},${cz} cells=${lines.filter((l) => l.includes("cell=")).length}`;
      },
      45_000
    );

    await ctx.step(
      "entrance screenshot",
      async () => {
        await rcon(ctx, `execute as ${BOT} at @s run tp @s ~ ~ ~ 0 0`);
        await ctx.sleep(400);
        await ctx.shot(bot, "entrance");
        return "shot";
      },
      30_000
    );

    await ctx.step(
      "junction screenshot",
      async () => {
        await rcon(ctx, `execute as ${BOT} at @s run tp @s 24.5 65 24.5 0 0`);
        await ctx.sleep(400);
        await ctx.shot(bot, "junction");
        return "shot";
      },
      30_000
    );

    await ctx.step(
      "exit screenshot",
      async () => {
        await rcon(ctx, `execute as ${BOT} at @s run tp @s 40.5 65 54.5 180 15`);
        await ctx.sleep(400);
        await ctx.shot(bot, "exit");
        return "shot";
      },
      30_000
    );

    await ctx.step(
      "loot chest screenshot",
      async () => {
        const lines = [];
        const listener = (text) => {
          const clean = String(text ?? "").replace(/§./g, "").trim();
          if (clean.includes("chest=")) lines.push(clean);
        };
        bot.on("messagestr", listener);
        bot.chat("/raid map");
        await ctx.sleep(1_200);
        bot.removeListener("messagestr", listener);
        if (lines.length === 0) throw new Error("no chest line");
        const [cx, cy, cz] = field(lines[0], "chest").split(",").map(Number);
        await rcon(
          ctx,
          `execute as ${BOT} at @s run tp @s ${cx + 0.5} ${cy} ${cz + 2.5} 180 20`
        );
        await ctx.sleep(600);
        const chestData = await rcon(
          ctx,
          `execute as ${BOT} at @s run data get block ${cx} ${cy} ${cz}`
        );
        if (!/LootTable|loot_table|Items/i.test(chestData)) {
          throw new Error(`chest block missing: ${chestData}`);
        }
        await ctx.shot(bot, "loot");
        return `chest=${cx},${cy},${cz}`;
      },
      45_000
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
        if (!reply.includes("戻り")) throw new Error(`leave: ${reply}`);
        if (start && distance(bot.entity.position, start) > 8) {
          throw new Error(`did not return: ${distance(bot.entity.position, start).toFixed(1)}`);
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
