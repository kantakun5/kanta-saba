// B-306: player-chat Webhook delivery + MC-skin avatar live scenario.
//
// Verifies on the isolated verify server:
// 1. Two bots join.
// 2. fugubot1 sends one synthetic chat containing the B306 prefix and raw
//    mention tokens (@everyone / <@...>).
// 3. fugubot2 receives the rendered chat in-game with the sender prefix and
//    the synthetic body intact.
//
// The mention neutralization and Webhook/author checks happen on the Discord
// side and are verified separately by distribution/scripts/verify-b306-webhook-live.mjs.
// This scenario never calls Discord or any external API.

export const budgetMs = 6 * 60 * 1000;

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";

function joinPattern(name) {
  return new RegExp(`${name} joined the game|${name} がゲームに参加`);
}

export async function run(ctx) {
  let bot1 = null;
  let bot2 = null;
  try {
    await ctx.step(
      "join fugubot1",
      async () => {
        const logWait = ctx.log.waitFor(joinPattern(BOT1), 90_000);
        bot1 = await ctx.bots.join(BOT1, 90_000);
        const line = await logWait;
        return line;
      },
      120_000
    );

    await ctx.step(
      "join fugubot2",
      async () => {
        const logWait = ctx.log.waitFor(joinPattern(BOT2), 90_000);
        bot2 = await ctx.bots.join(BOT2, 90_000);
        const line = await logWait;
        await ctx.sleep(1_000);
        return line;
      },
      120_000
    );

    await ctx.step(
      "synthetic webhook chat",
      async () => {
        const prefix = `B306-WEBHOOK-TEST-${Date.now()}`;
        const text = `${prefix} @everyone <@123456789012345678>`;
        const heard = ctx.bots.waitMessage(bot2, (t) => t.includes(prefix), 20_000);
        const logged = ctx.log.waitFor(new RegExp(prefix), 20_000);
        bot1.chat(text);
        const message = await heard;
        const line = await logged;
        if (!message.includes(BOT1)) {
          throw new Error(`expected rendered sender prefix ${BOT1} in: ${message}`);
        }
        if (!message.includes(prefix)) {
          throw new Error(`expected synthetic prefix in rendered chat: ${message}`);
        }
        return `bot2=${message} log=${line}`;
      },
      30_000
    );

    await ctx.step(
      "no fugu/via errors",
      async () => {
        const scan = ctx.log.scanErrors();
        if (scan.fuguOrViaCount > 0) {
          const sample = scan.lines
            .filter((line) => line.fuguOrVia)
            .slice(0, 3)
            .map((line) => line.text)
            .join(" || ");
          throw new Error(sample || `fugu/via errors=${scan.fuguOrViaCount}`);
        }
        return `newErrorCount=${scan.total} fuguVia=0`;
      },
      10_000
    );
  } finally {
    await ctx.bots.disconnect();
  }
}
