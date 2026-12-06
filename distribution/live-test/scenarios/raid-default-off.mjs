// B-133 RAID SAFETY GATE: default-off smoke. No config swap.
// Run this first in a fresh disposable server so FuguRaid writes its default
// config.yml (raid.enabled: false). Then run raid-safety-gate.
// Checks the plugin answers every subcommand "disabled" and never creates the
// raid world. The disabled message is also checked after the bot is opped.

const BOT = "fugubot1";

async function rcon(ctx, command) {
  return String(await ctx.rcon.command(command));
}

async function chat(ctx, bot, command, predicate, timeoutMs = 15_000) {
  const heard = ctx.bots.waitMessage(bot, predicate, timeoutMs);
  bot.chat(command);
  return heard;
}

function plain(text) {
  return String(text ?? "").replace(/§./g, "").trim();
}

export const budgetMs = 240_000;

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
      "plugin reports disabled at startup",
      async () => {
        const line = await ctx.log.waitFor(/FuguRaid disabled by config/, 15_000);
        return line.trim();
      },
      20_000
    );

    await ctx.step(
      "non-op commands return disabled and create no world",
      async () => {
        await rcon(ctx, `deop ${BOT}`).catch(() => "(already deopped)");
        await ctx.sleep(500);
        const before = ctx.log.length();
        for (const command of ["/raid test 12345", "/raid map", "/raid status"]) {
          const reply = await chat(
            ctx,
            bot,
            command,
            (text) => plain(text).includes("無効"),
            12_000
          );
          if (!plain(reply).includes("無効")) {
            throw new Error(`${command}: ${plain(reply)}`);
          }
          await ctx.sleep(1_200);
        }
        await ctx.sleep(1_000);
        const window = ctx.log.textSince(before);
        if (/Raid world created|Raid P1 rebuilt/.test(window)) {
          throw new Error("raid world was created while disabled");
        }
        return "all subcommands returned disabled; no world creation log";
      },
      60_000
    );

    await ctx.step(
      "admin is still refused while disabled",
      async () => {
        opped = true;
        await rcon(ctx, `op ${BOT}`);
        await ctx.sleep(800);
        const before = ctx.log.length();
        const reply = await chat(
          ctx,
          bot,
          "/raid rebuild 777",
          (text) => plain(text).includes("無効"),
          12_000
        );
        if (!plain(reply).includes("無効")) {
          throw new Error(`op rebuild while disabled: ${plain(reply)}`);
        }
        await ctx.sleep(1_000);
        const window = ctx.log.textSince(before);
        if (/Raid world created|Raid P1 rebuilt/.test(window)) {
          throw new Error("raid world was created by an admin while disabled");
        }
        return "op rebuild refused; no world creation log";
      },
      40_000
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
