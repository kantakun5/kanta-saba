// AxMinions chest linking is a sneak-click (LinkingListener), which 26.1 bots do not
// reliably perform. This scenario stays on RCON plus one player command:
// the toggle defaults off, seller give stays denied, and `minionsell run`
// sells nothing while nobody is left enabled.
// Player commands stay 11 seconds apart (command-spam-threshold-seconds=10).

export const budgetMs = 4 * 60 * 1000;

const BOT = "fugubot1";
const COMMAND_GAP_MS = 11_000;

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

export async function run(ctx) {
  let bot = null;
  let lastCommandAt = 0;

  ctx.note(
    "not covered: a placed minion, a linked chest, or a real ledger credit. Linking is a sneak interaction."
  );

  async function rcon(command) {
    return strip(await ctx.rcon.command(command));
  }

  async function playerCommand(text, pred) {
    const wait = lastCommandAt + COMMAND_GAP_MS - Date.now();
    if (wait > 0) await ctx.sleep(wait);
    lastCommandAt = Date.now();
    const seen = [];
    const onMsg = (message) => seen.push(strip(message));
    bot.on("messagestr", onMsg);
    const heard = ctx.bots.waitMessage(bot, (line) => pred(strip(line)), 15_000);
    bot.chat(text);
    try {
      return strip(await heard);
    } catch (err) {
      throw new Error(`${text}: ${err.message}; saw=${seen.join(" | ") || "(none)"}`);
    } finally {
      bot.removeListener("messagestr", onMsg);
    }
  }

  try {
    await ctx.step(
      "plugin enabled",
      async () => {
        const line = await ctx.log.waitFor(/FuguMinionBridge enabled/, 30_000);
        const plugins = await rcon("plugins");
        if (!plugins.includes("FuguMinionBridge")) {
          throw new Error(`plugins missing FuguMinionBridge: ${plugins}`);
        }
        return line.match(/FuguMinionBridge enabled.*/)[0];
      },
      40_000
    );

    await ctx.step(
      "join",
      async () => {
        bot = await ctx.bots.join(BOT, 90_000);
        await rcon(`op ${BOT}`);
        await rcon(`gamemode creative ${BOT}`);
        return BOT;
      },
      120_000
    );

    await ctx.step(
      "toggle defaults off",
      async () => {
        const reply = await playerCommand("/minionsell status", (line) => line.includes("自動売却はオフ"));
        if (!reply.includes("オフ")) throw new Error(reply);
        return reply;
      },
      20_000
    );

    await ctx.step(
      "turn on then off",
      async () => {
        const on = await playerCommand("/minionsell on", (line) => line.includes("オンにしました"));
        const off = await playerCommand("/minionsell off", (line) => line.includes("オフにしました"));
        return `${on} | ${off}`;
      },
      70_000
    );

    await ctx.step(
      "seller give still denied",
      async () => {
        const reply = await playerCommand(
          "/axminions give fugubot1 seller 1",
          (line) => line.toLowerCase().includes("seller")
        );
        if (!reply.toLowerCase().includes("disabled")) {
          throw new Error(`seller was not denied: ${reply}`);
        }
        return reply;
      },
      40_000
    );

    await ctx.step(
      "run sells nothing while disabled",
      async () => {
        const reply = await rcon("minionsell run");
        if (!reply.includes("売れる荷物はありません") && !reply.includes("ミニオンプラグインが無い")) {
          throw new Error(reply);
        }
        return reply;
      },
      20_000
    );
  } finally {
    if (bot) {
      try {
        await rcon(`deop ${BOT}`);
      } catch (err) {
        ctx.note(`deop failed: ${err.message}`);
      }
    }
  }
}
