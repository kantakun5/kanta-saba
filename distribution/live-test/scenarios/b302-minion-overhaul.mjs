// B-302 minion-overhaul regression scenario (V-12 subset of the contract addendum).
// AxMinions chest linking is a sneak-click (LinkingListener), which 26.2 bots do not
// reliably perform, and the new upgrade/milestone/life-XP panel actions require a
// Companion session. This scenario therefore stays on RCON plus player commands:
// the bundled overhaul flags default OFF, the autosell toggle defaults off, the
// seller give stays denied, no new chat subcommand surface appears, and
// `minionsell run` sells nothing while nobody is left enabled.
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
  ctx.note(
    "not covered: Companion /menu panel tokens, upgrade charge/apply, milestone claim, and life-XP grants. " +
      "Those need the Fabric Companion real client (scenario minion-overhaul-ui, V-14) and stay disabled " +
      "by default (minion-overhaul.*-enabled=false in the bundled FuguMinionBridge config); " +
      "this Mineflayer bot has no Companion session, so panel actions are unreachable here."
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
      "plugin enabled with intervalMinutes=5 and capCoins=0",
      async () => {
        // ctx.log.waitFor returns match[0] only (distribution/live-test/lib/log.mjs),
        // so the regex must span the rest of the enable line to capture its values
        // (e.g. "FuguMinionBridge enabled intervalMinutes=5 capCoins=0").
        // Verification slots keep an existing config.yml that the stage never auto-rewrites,
        // so the B-302 isolation setup updates interval-minutes to 5 for this run and the
        // slot is restored from its pre-run backup afterwards (B-302 plan §3-E). The expected
        // 5 here is therefore that setup-set value, not proof of the bundled default; the
        // bundled config default (5) is pinned by OverhaulFlagsAndConfigTest and the code
        // fallback default is 5 (getInt("interval-minutes", 5)). The feature flags themselves
        // are config-side (minion-overhaul.*-enabled=false) and will additionally be pinned by
        // the real-client panel shape in minion-overhaul-ui once V-14 is approved and run.
        const enabledLine = await ctx.log.waitFor(
          /FuguMinionBridge enabled[^\r\n]*/,
          30_000
        );
        if (!enabledLine.includes("intervalMinutes=5")) {
          throw new Error(`expected intervalMinutes=5 in enable log, got: ${enabledLine}`);
        }
        if (!enabledLine.includes("capCoins=0")) {
          throw new Error(`expected capCoins=0 in enable log, got: ${enabledLine}`);
        }
        const plugins = await rcon("plugins");
        if (!plugins.includes("FuguMinionBridge")) {
          throw new Error(`plugins missing FuguMinionBridge: ${plugins}`);
        }
        return enabledLine;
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

    await ctx.step(
      "no new chat subcommand while overhaul flags default off",
      async () => {
        // The overhaul adds panel actions only (Companion /menu); the chat command
        // surface must stay at [on|off|status|run]. An unknown subcommand answers
        // with usage only and must not toggle anything.
        const usage = await playerCommand("/minionsell overhaul", (line) => line.includes("使い方:"));
        if (!usage.includes("[on|off|status|run]")) {
          throw new Error(`usage lost the legacy subcommand list: ${usage}`);
        }
        const stillOff = await playerCommand(
          "/minionsell status",
          (line) => line.includes("自動売却はオフ")
        );
        return `${usage} | ${stillOff}`;
      },
      70_000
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
