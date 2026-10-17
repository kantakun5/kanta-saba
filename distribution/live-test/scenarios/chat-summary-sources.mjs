// B-090 absence summary sources. Not run by the implementation chat.
//
// Lowers the in-memory gate with RCON, then checks that nine items while
// someone is away do not produce an automatic summary. A tenth absence, after
// another quit, is summarized only when the Kimi key file exists.
// If plugins/FuguDiscordHub/kimi-api-key.txt is missing or empty, the summary
// body is a labelled skip. That file is never read or logged. The Japanese
// lines and the 1h/10 gate are covered by unit tests.
// Player commands stay 11s apart. Public chat is not a command.
// This file does not stage the jar and does not touch production.

import fs from "node:fs";
import path from "node:path";

export const budgetMs = 10 * 60 * 1000;

const STAYER = "fugubot1";
const LEAVER = "fugubot2";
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

function keyPresent() {
  const file = path.join(serverRoot(), "plugins", "FuguDiscordHub", "kimi-api-key.txt");
  return fs.existsSync(file) && fs.statSync(file).size > 0;
}

export async function run(ctx) {
  let skip = "";
  let stayer = null;
  let leaver = null;
  const hasKey = keyPresent();
  try {
    await ctx.step(
      "しきい値",
      async () => {
        const threshold = strip(await ctx.rcon.command("fugudiscord summary threshold-minutes 0"));
        const minimum = strip(await ctx.rcon.command("fugudiscord summary min-messages 10"));
        if (!threshold.includes("不在のしきい値") || !minimum.includes("必要な発言数")) {
          skip = "SKIP: summary threshold command unavailable";
          ctx.note(`${skip} threshold=${threshold.slice(0, 120)} minimum=${minimum.slice(0, 120)}`);
          return skip;
        }
        if (!hasKey) {
          ctx.note("SKIP body: kimi-api-key.txt is not on the verify server. Unit tests cover the summary text.");
        }
        return `${threshold} ${minimum} key=${hasKey ? "present" : "absent"}`;
      },
      30_000
    );
    if (skip) return;

    await ctx.step(
      "参加",
      async () => {
        stayer = await ctx.bots.join(STAYER, 90_000);
        leaver = await ctx.bots.join(LEAVER, 90_000);
        await ctx.sleep(1_000);
        return "both in";
      },
      150_000
    );

    await ctx.step(
      "9件では自動にならない",
      async () => {
        leaver.quit("summary gap");
        await ctx.sleep(2_000);
        for (let i = 0; i < 7; i++) {
          stayer.chat(`不在中のゲーム発言 ${i}`);
          await ctx.sleep(500);
        }
        const injected = strip(await ctx.rcon.command("fugudiscord inject cara discordから一言"));
        const event = strip(
          await ctx.rcon.command("fugudiscord inject-event ACHIEVEMENT テストが実績「石」を達成した")
        );
        if (!injected.toLowerCase().includes("inject") || !event.toLowerCase().includes("achievement")) {
          throw new Error(`inject failed: ${injected.slice(0, 80)} ${event.slice(0, 80)}`);
        }
        await ctx.sleep(1_000);
        leaver = await ctx.bots.join(LEAVER, 90_000);
        const lines = [];
        const onMsg = (message) => lines.push(strip(message));
        leaver.on("messagestr", onMsg);
        try {
          await ctx.sleep(12_000);
        } finally {
          leaver.removeListener("messagestr", onMsg);
        }
        const blob = lines.join(" / ");
        if (blob.includes("不在中の会話")) {
          throw new Error(`summary fired below 10 items: ${blob.slice(0, 180)}`);
        }
        return "no auto summary for 7 chat + discord + event";
      },
      150_000
    );

    if (!hasKey) {
      await ctx.step(
        "まとめ本文",
        async () => {
          const note = "SKIP: key file absent. Fallback is off text and silent auto, covered by unit tests.";
          ctx.note(note);
          return note;
        },
        5_000
      );
      return;
    }

    await ctx.step(
      "10件でまとめ",
      async () => {
        leaver.quit("summary gap 2");
        await ctx.sleep(2_000);
        for (let i = 0; i < 10; i++) {
          stayer.chat(`二度目の不在 ${i}`);
          await ctx.sleep(500);
        }
        leaver = await ctx.bots.join(LEAVER, 90_000);
        const summary = ctx.bots.waitMessage(
          leaver,
          (text) => {
            const line = strip(text);
            return line.includes("不在中の会話") || line.includes("まとめを作れませんでした");
          },
          200_000
        );
        const line = strip(await summary);
        if (line.includes("まとめを作れませんでした")) {
          throw new Error(`summary failed: ${line.slice(0, 160)}`);
        }
        if (!line.includes("不在中の会話")) {
          throw new Error(`summary header missing: ${line.slice(0, 160)}`);
        }
        return line.slice(0, 200);
      },
      260_000
    );

    await ctx.step(
      "matome の間隔",
      async () => {
        // Auto summaries do not consume the /matome gap. The first /matome is allowed.
        await ctx.sleep(COMMAND_GAP_MS);
        const firstWait = ctx.bots.waitMessage(
          leaver,
          (text) => {
            const line = strip(text);
            return (
              line.includes("不在中の会話") ||
              line.includes("まとめを作っています") ||
              line.includes("まとめは")
            );
          },
          40_000
        );
        leaver.chat("/matome");
        const first = strip(await firstWait);
        if (first.includes("分に1回")) return first.slice(0, 80);
        await ctx.sleep(COMMAND_GAP_MS);
        const secondWait = ctx.bots.waitMessage(
          leaver,
          (text) => strip(text).includes("まとめは"),
          20_000
        );
        leaver.chat("/matome");
        const second = strip(await secondWait);
        if (!second.includes("分に1回")) {
          throw new Error(`rate limit missing: ${second.slice(0, 160)}`);
        }
        return second.slice(0, 80);
      },
      90_000
    );
  } finally {
    await ctx.bots.disconnect();
  }
}
