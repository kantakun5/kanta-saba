// B-168 Wave 1 Discord chat hardening & server emoji live verification.
//
// Verifies on the isolated verify server:
// 1. Two bots join.
// 2. D-068 chat rendering without double sender prefix or snowflake leak.
// 3. /fugudiscord inject custom emoji <:blobcat:...> and :x: -> U+274C rendering.
// 4. /chatsound toggle Japanese messages and chatsound-prefs.tsv persistence.
// 5. /fugudiscord inject-emoji + /emoji search + /emoji list 1.
// 6. /fugudiscord catchup + async plugins/FuguDiscordHub/chat-log.tsv write.
//
// Player commands stay at least 11s apart per player.
// This file does not stage the jar or touch production.

import fs from "node:fs";
import path from "node:path";

export const budgetMs = 5 * 60 * 1000;

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const EMOJI_ID = "123456789012345678";
const TEST_EMOJI = "00_fugutest";
const COMMAND_GAP_MS = 11_000;

function strip(text) {
  return String(text ?? "").replace(/§./g, "");
}

function serverRoot() {
  const home = process.env.FUGU_SERVER;
  if (!home) throw new Error("FUGU_SERVER is not set");
  if (home.includes("コピー")) throw new Error("refusing a production-looking path");
  return home;
}

async function waitForFileMatch(ctx, filePath, predicate, description, timeoutMs = 4_000) {
  const deadline = Date.now() + timeoutMs;
  let lastContent = "";
  while (Date.now() < deadline) {
    if (fs.existsSync(filePath) && fs.statSync(filePath).size > 0) {
      lastContent = fs.readFileSync(filePath, "utf8");
      if (predicate(lastContent)) {
        return { size: fs.statSync(filePath).size, content: lastContent };
      }
    }
    await ctx.sleep(200);
  }
  throw new Error(
    `Timed out waiting for ${description} in ${filePath}: ${lastContent.slice(0, 200)}`
  );
}

function waitRenderedMessage(bot, predicate, timeoutMs = 20_000) {
  return new Promise((resolve, reject) => {
    const seen = [];
    const timer = setTimeout(() => {
      bot.removeListener("message", onMessage);
      reject(
        new Error(
          `rendered chat timeout (${timeoutMs}ms); last ${seen.length}: ${JSON.stringify(seen)}`
        )
      );
    }, timeoutMs);
    function onMessage(msg) {
      const rendered = strip((msg?.unsigned ?? msg)?.toString?.() ?? "");
      const raw = strip(msg?.toString?.() ?? "");
      const json = msg?.unsigned?.json ?? msg?.json ?? null;
      const entry = {
        rendered,
        raw,
        hasUnsigned: Boolean(msg?.unsigned),
        json,
      };
      seen.push({ rendered, raw });
      if (seen.length > 10) {
        seen.shift();
      }
      if (predicate(entry)) {
        clearTimeout(timer);
        bot.removeListener("message", onMessage);
        resolve(entry);
      }
    }
    bot.on("message", onMessage);
  });
}

export async function run(ctx) {
  let bot1 = null;
  let bot2 = null;
  try {
    await ctx.step(
      "参加",
      async () => {
        bot1 = await ctx.bots.join(BOT1, 90_000);
        bot2 = await ctx.bots.join(BOT2, 90_000);
        await ctx.sleep(1_000);
        return "both joined";
      },
      150_000
    );

    await ctx.step(
      "D-068 と本文非破壊",
      async () => {
        const heard = waitRenderedMessage(
          bot2,
          ({ rendered }) => rendered.includes(BOT1) && rendered.includes("こんにちは :x:"),
          20_000
        );
        bot1.chat("こんにちは :x:");
        const { rendered, raw, hasUnsigned } = await heard;
        if (!rendered.startsWith(`${BOT1}:`)) {
          throw new Error(`expected D-068 prefix "${BOT1}:", got: ${rendered}`);
        }
        if (rendered.includes(`${BOT1}:${BOT1}:`)) {
          throw new Error(`double sender name detected: ${rendered}`);
        }
        if (/\b\d{17,20}\b/.test(rendered)) {
          throw new Error(`numeric snowflake leaked: ${rendered}`);
        }
        if (hasUnsigned && raw !== "こんにちは :x:") {
          throw new Error(`expected unmutated plainMessage "こんにちは :x:", got: ${raw}`);
        }
        return hasUnsigned ? `${rendered} (raw=${raw})` : rendered;
      },
      30_000
    );

    await ctx.step(
      "Discord注入と絵文字(:x:とカスタム)",
      async () => {
        const heard = waitRenderedMessage(
          bot2,
          ({ rendered }) => rendered.includes("EmojiBot") && rendered.includes("hello"),
          20_000
        );
        const reply = await ctx.rcon.command(
          `fugudiscord inject EmojiBot <:blobcat:${EMOJI_ID}> :x: hello`
        );
        const { rendered, json } = await heard;
        if (!rendered.includes(":blobcat:") || !rendered.includes("\u274C")) {
          throw new Error(`expected :blobcat: and \u274C in line: ${rendered}`);
        }
        if (rendered.includes(`<:blobcat:${EMOJI_ID}>`) || rendered.includes(":x:")) {
          throw new Error(`raw emoji token leaked: ${rendered}`);
        }
        const wireJson = JSON.stringify(json ?? {});
        const expectedInsertion = `fugu_emoji:${EMOJI_ID}:blobcat`;
        if (!wireJson.includes(expectedInsertion)) {
          throw new Error(
            `expected insertion "${expectedInsertion}" in component JSON: ${wireJson.slice(0, 200)}`
          );
        }
        return `${rendered} rcon=${strip(reply).slice(0, 80)}`;
      },
      30_000
    );

    await ctx.step(
      "チャット通知音トグルと永続化",
      async () => {
        const waitToggle = () =>
          ctx.bots.waitMessage(
            bot1,
            (text) => {
              const line = strip(text);
              return (
                line.includes("チャット通知音をオフにしました") ||
                line.includes("チャット通知音をオンにしました")
              );
            },
            20_000
          );

        const firstP = waitToggle();
        bot1.chat("/chatsound");
        let first = strip(await firstP);
        if (first.includes("オンにしました")) {
          // Normalize if left OFF from an earlier run.
          await ctx.sleep(COMMAND_GAP_MS);
          const offP = waitToggle();
          bot1.chat("/chatsound");
          first = strip(await offP);
        }
        if (!first.includes("チャット通知音をオフにしました")) {
          throw new Error(`expected OFF message, got: ${first}`);
        }
        const botUuid = String(bot1?.player?.uuid || bot1?.uuid || "").toLowerCase();
        const prefsPath = path.join(serverRoot(), "plugins", "FuguDiscordHub", "chatsound-prefs.tsv");
        const offNeedle = botUuid ? `${botUuid}\t0` : "\t0";
        await waitForFileMatch(
          ctx,
          prefsPath,
          (text) => text.toLowerCase().includes(offNeedle),
          `OFF entry (${offNeedle})`
        );

        await ctx.sleep(COMMAND_GAP_MS);
        const secondP = waitToggle();
        bot1.chat("/chatsound");
        const second = strip(await secondP);
        if (!second.includes("チャット通知音をオンにしました")) {
          throw new Error(`expected ON message, got: ${second}`);
        }

        const onNeedle = botUuid ? `${botUuid}\t1` : "\t1";
        const { size } = await waitForFileMatch(
          ctx,
          prefsPath,
          (text) => {
            const lower = text.toLowerCase();
            return lower.includes(onNeedle) && (!botUuid || !lower.includes(offNeedle));
          },
          `ON entry (${onNeedle})`
        );
        return `off->on ok prefsBytes=${size}`;
      },
      60_000
    );

    await ctx.step(
      "サーバー絵文字カタログ注入と /emoji search・list",
      async () => {
        const injectReply = strip(
          await ctx.rcon.command(`fugudiscord inject-emoji ${TEST_EMOJI} ${EMOJI_ID} false`)
        );
        if (!injectReply.includes(TEST_EMOJI)) {
          throw new Error(`inject-emoji failed: ${injectReply}`);
        }

        const searchWait = ctx.bots.waitMessage(
          bot2,
          (text) => strip(text).includes(`:${TEST_EMOJI}:`),
          20_000
        );
        bot2.chat(`/emoji search ${TEST_EMOJI}`);
        const searchLine = strip(await searchWait);

        await ctx.sleep(COMMAND_GAP_MS);
        const listHeaderWait = ctx.bots.waitMessage(
          bot2,
          (text) => strip(text).includes("サーバー絵文字一覧"),
          20_000
        );
        const listEntryWait = ctx.bots.waitMessage(
          bot2,
          (text) => strip(text).includes(`:${TEST_EMOJI}:`),
          20_000
        );
        bot2.chat("/emoji list 1");
        const listHeader = strip(await listHeaderWait);
        const listLine = strip(await listEntryWait);
        return `search=${searchLine} header=${listHeader} list=${listLine}`;
      },
      60_000
    );

    await ctx.step(
      "catchup と非同期 chat-log",
      async () => {
        const catchup = strip(await ctx.rcon.command("fugudiscord catchup"));
        if (!catchup.includes("こんにちは") || !catchup.includes("EmojiBot")) {
          throw new Error(`catchup missing recent chat: ${catchup.slice(0, 200)}`);
        }
        const chatLogPath = path.join(serverRoot(), "plugins", "FuguDiscordHub", "chat-log.tsv");
        const { size } = await waitForFileMatch(
          ctx,
          chatLogPath,
          (text) => text.includes("こんにちは") && text.includes("EmojiBot"),
          "both こんにちは and EmojiBot"
        );
        return `catchup ok chatLogBytes=${size}`;
      },
      30_000
    );
  } finally {
    await ctx.bots.disconnect();
  }
}
