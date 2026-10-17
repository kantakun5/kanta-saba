// B-091. Does not stage jars, start MediaGateway, open playit, or render pixels.
// Bots have no Companion. Playback of webp / animated GIF is visual:
// docs/ops/VISUAL-CHECKS.md section "webp と動く GIF".
// This file only checks the server still rejects a non-Discord image URL.

const COMMAND_GAP_MS = 11_000;

export const budgetMs = 3 * 60 * 1000;

function joinPattern(name) {
  return new RegExp(`${name} joined the game|${name} がゲームに参加`);
}

export async function run(ctx) {
  let bot1 = null;
  await ctx.note(
    "webp and animated GIF playback is visual only: docs/ops/VISUAL-CHECKS.md"
  );
  await ctx.step(
    "join fugubot1",
    async () => {
      const logWait = ctx.log.waitFor(joinPattern("fugubot1"), 90_000);
      bot1 = await ctx.bots.join("fugubot1", 90_000);
      return await logWait;
    },
    120_000
  );

  await ctx.step(
    "reject non-discord host",
    async () => {
      await ctx.sleep(COMMAND_GAP_MS);
      const heard = ctx.bots.waitMessage(
        bot1,
        (text) => text.includes("画像URLを拒否しました") && text.includes("BAD_HOST"),
        20_000
      );
      bot1.chat("/media inbound https://evil.example/a.webp");
      const message = await heard;
      if (message.includes("クリックで見る")) {
        throw new Error("rejected url still offered a click line: " + message);
      }
      if (message.includes("evil.example")) {
        throw new Error("reject echoed the url: " + message);
      }
      return message;
    },
    40_000
  );
}
