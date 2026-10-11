// B-076 emoji text on the verify server.
//
// DiscordSRV still owns delivery. This file checks the game side a bot can see:
// /fugudiscord inject is rewritten before it is broadcast. Custom emoji tokens
// become :name:. A supplementary-plane emoji becomes a shortcode. A BMP symbol
// the vanilla font can draw stays. @everyone is left as text.
//
// Discord itself is not connected from this harness, so the Minecraft-to-Discord
// custom-emoji mention and the @everyone ping stay labelled skips.
// Player chat commands stay 11s apart. RCON is not a player command.
// This file does not stage the jar or read secrets.

export const budgetMs = 4 * 60 * 1000;

const USER = "fugubot1";
const ID = "123456789012345678";

function strip(text) {
  return String(text ?? "").replace(/§./g, "");
}

export async function run(ctx) {
  let bot = null;
  try {
    await ctx.step(
      "参加",
      async () => {
        bot = await ctx.bots.join(USER, 90_000);
        await ctx.sleep(1_000);
        return "joined";
      },
      120_000
    );

    await ctx.step(
      "カスタム絵文字は名前",
      async () => {
        const heard = ctx.bots.waitMessage(bot, (text) => strip(text).includes(":blobcat:"), 20_000);
        const reply = await ctx.rcon.command(
          `fugudiscord inject EmojiBot <:blobcat:${ID}> hello`
        );
        const line = strip(await heard);
        if (line.includes(`<:blobcat:${ID}>`)) {
          throw new Error(`custom token leaked: ${line}`);
        }
        return `${line} rcon=${strip(reply).slice(0, 80)}`;
      },
      30_000
    );

    await ctx.step(
      "フォント外の絵文字は短い名前",
      async () => {
        const heard = ctx.bots.waitMessage(bot, (text) => strip(text).includes(":grinning:"), 20_000);
        await ctx.rcon.command("fugudiscord inject EmojiBot " + String.fromCodePoint(0x1f600));
        const line = strip(await heard);
        if (line.includes(String.fromCodePoint(0x1f600))) {
          throw new Error(`raw grinning face leaked: ${line}`);
        }
        return line;
      },
      30_000
    );

    await ctx.step(
      "フォント内の記号はそのまま",
      async () => {
        const heart = "\u2764";
        const heard = ctx.bots.waitMessage(bot, (text) => strip(text).includes(heart), 20_000);
        await ctx.rcon.command(`fugudiscord inject EmojiBot ${heart}`);
        const line = strip(await heard);
        if (line.includes(":heart:") && !line.includes(heart)) {
          throw new Error(`heart was renamed: ${line}`);
        }
        return line;
      },
      30_000
    );

    await ctx.step(
      "everyone は文字のまま",
      async () => {
        const heard = ctx.bots.waitMessage(bot, (text) => strip(text).includes("@everyone"), 20_000);
        await ctx.rcon.command("fugudiscord inject EmojiBot @everyone");
        const line = strip(await heard);
        if (line.includes("<@") || line.includes("<@&")) {
          throw new Error(`mention syntax appeared: ${line}`);
        }
        ctx.note("SKIP: Discord-side @everyone ping is not checked (no Discord client in this harness)");
        ctx.note("SKIP: Minecraft-to-Discord custom emoji rendering is not checked (DiscordSRV translateEmotes runs after the hook)");
        return line;
      },
      30_000
    );

    await ctx.step(
      "ゲーム内の入力はそのまま見える",
      async () => {
        const heard = ctx.bots.waitMessage(bot, (text) => strip(text).includes(":smile:"), 20_000);
        bot.chat(":smile: こんにちは");
        return strip(await heard);
      },
      30_000
    );
  } finally {
    await ctx.bots.disconnect();
  }
}
