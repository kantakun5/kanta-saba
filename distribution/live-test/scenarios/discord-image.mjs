// B-074 server side of Discord image click-to-load.
// Does not stage jars, start MediaGateway, or open a Fabric client.
// Bots have no Companion, so they cannot render the preview. That is in
// docs/ops/VISUAL-CHECKS.md.
//
// Player chat commands stay 11s apart (command-spam-threshold-seconds=10).
// A rejected URL must not broadcast a click line. An allowlisted Discord CDN
// URL broadcasts a click id and does not put the URL in that line.
// /media show asks the gateway (often DOWN here) and must not echo the URL.

const COMMAND_GAP_MS = 11_000;

export const budgetMs = 6 * 60 * 1000;

function joinPattern(name) {
  return new RegExp(`${name} joined the game|${name} がゲームに参加`);
}

export async function run(ctx) {
  let bot1 = null;
  let bot2 = null;
  await ctx.note(
    "client render is not covered: docs/ops/VISUAL-CHECKS.md Discord image section"
  );
  try {
    await ctx.step(
      "join fugubot1",
      async () => {
        const logWait = ctx.log.waitFor(joinPattern("fugubot1"), 90_000);
        bot1 = await ctx.bots.join("fugubot1", 90_000);
        const line = await logWait;
        return line;
      },
      120_000
    );

    await ctx.step(
      "join fugubot2",
      async () => {
        const logWait = ctx.log.waitFor(joinPattern("fugubot2"), 90_000);
        bot2 = await ctx.bots.join("fugubot2", 90_000);
        return await logWait;
      },
      120_000
    );

    await ctx.step(
      "reject non-discord host",
      async () => {
        const heard = ctx.bots.waitMessage(
          bot1,
          (text) => text.includes("画像URLを拒否しました") && text.includes("BAD_HOST"),
          20_000
        );
        bot1.chat("/media inbound https://evil.example/a.png");
        const message = await heard;
        if (message.includes("クリックで見る")) {
          throw new Error("rejected url still offered a click line: " + message);
        }
        if (message.includes("evil.example")) {
          throw new Error("reject echoed the url: " + message);
        }
        return message;
      },
      30_000
    );

    await ctx.step(
      "reject http scheme",
      async () => {
        await ctx.sleep(COMMAND_GAP_MS);
        const heard = ctx.bots.waitMessage(
          bot1,
          (text) => text.includes("画像URLを拒否しました") && text.includes("BAD_SCHEME"),
          20_000
        );
        bot1.chat("/media inbound http://cdn.discordapp.com/attachments/1/2/a.png");
        const message = await heard;
        if (message.includes("cdn.discordapp.com")) {
          throw new Error("reject echoed the url: " + message);
        }
        return message;
      },
      40_000
    );

    let offerId = "";
    await ctx.step(
      "broadcast click id without the url",
      async () => {
        await ctx.sleep(COMMAND_GAP_MS);
        const stamp = Date.now().toString(16);
        const heard = ctx.bots.waitMessage(
          bot2,
          (text) => text.includes("fugubot1 クリックで見る id="),
          20_000
        );
        bot1.chat(
          `/media inbound https://cdn.discordapp.com/attachments/1/2/fugu-${stamp}.png`
        );
        const message = await heard;
        if (message.includes("cdn.discordapp.com") || message.includes(stamp)) {
          throw new Error("click line contained the url: " + message);
        }
        const match = message.match(/id=([0-9a-f]{8})/);
        if (!match) throw new Error("missing offer id: " + message);
        offerId = match[1];
        return message;
      },
      40_000
    );

    await ctx.step(
      "show does not echo the url",
      async () => {
        await ctx.sleep(COMMAND_GAP_MS);
        const heard = ctx.bots.waitMessage(
          bot1,
          (text) => text.includes("表示できません"),
          40_000
        );
        bot1.chat(`/media show ${offerId}`);
        const message = await heard;
        if (message.includes("cdn.discordapp.com") || message.includes("http")) {
          throw new Error("show echoed a url: " + message);
        }
        return message;
      },
      60_000
    );

    await ctx.step(
      "unknown offer id",
      async () => {
        await ctx.sleep(COMMAND_GAP_MS);
        const heard = ctx.bots.waitMessage(
          bot1,
          (text) => text.includes("不明な画像"),
          20_000
        );
        bot1.chat("/media show deadbeef");
        return await heard;
      },
      40_000
    );
  } finally {
    await ctx.note("gateway may be DOWN; show is expected to fail closed without bytes");
  }
}
