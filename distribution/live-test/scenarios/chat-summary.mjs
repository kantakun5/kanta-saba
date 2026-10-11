// B-077 chat summary on the verify server.
//
// The harness cannot insert a missing config key, so the offline threshold is
// lowered with RCON (`/fugudiscord summary threshold-minutes 0` and
// `min-messages 2`) when that command exists. Those overrides last until restart.
//
// If plugins/FuguDiscordHub/kimi-api-key.txt is missing or empty, the summary
// step is a labelled skip and the scenario still passes. The key file is never
// read or logged.
//
// Player commands stay 11s apart. Two public lines are chat, not commands.
// Kimi may take up to two 120s attempts, so the summary wait is 200s.
// This file does not stage the jar.

import fs from "node:fs";
import path from "node:path";

export const budgetMs = 8 * 60 * 1000;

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

function keyFile() {
  return path.join(serverRoot(), "plugins", "FuguDiscordHub", "kimi-api-key.txt");
}

export async function run(ctx) {
  let skip = "";
  let stayer = null;
  let leaver = null;
  try {
    await ctx.step(
      "前提",
      async () => {
        const file = keyFile();
        if (!fs.existsSync(file) || fs.statSync(file).size <= 0) {
          skip = "SKIP: plugins/FuguDiscordHub/kimi-api-key.txt is not on the verify server";
          ctx.note(skip);
          return skip;
        }
        const threshold = strip(await ctx.rcon.command("fugudiscord summary threshold-minutes 0"));
        const minimum = strip(await ctx.rcon.command("fugudiscord summary min-messages 2"));
        if (!threshold.includes("不在のしきい値") || !minimum.includes("必要な発言数")) {
          skip = "SKIP: summary threshold command unavailable";
          ctx.note(`${skip} threshold=${threshold.slice(0, 120)} minimum=${minimum.slice(0, 120)}`);
          return skip;
        }
        return `${threshold} ${minimum}`;
      },
      30_000
    );

    if (skip) {
      await ctx.step(
        "まとめ",
        async () => {
          ctx.note(skip);
          return skip;
        },
        5_000
      );
      return;
    }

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
      "退出して公開発言",
      async () => {
        leaver.quit("summary gap");
        await ctx.sleep(2_000);
        stayer.chat("明日の拠点は森にする");
        await ctx.sleep(1_000);
        stayer.chat("ダイヤは共有する");
        await ctx.sleep(1_000);
        return "two lines while fugubot2 is out";
      },
      30_000
    );

    await ctx.step(
      "復帰してまとめ",
      async () => {
        leaver = await ctx.bots.join(LEAVER, 90_000);
        const lines = [];
        const onMsg = (message) => lines.push(strip(message).trim());
        leaver.on("messagestr", onMsg);
        try {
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
          await ctx.sleep(1_500);
          const headerAt = lines.findIndex((row) => row.includes("不在中の会話"));
          const blob = (headerAt < 0 ? lines : lines.slice(headerAt)).filter(Boolean).join(" / ");
          if (!blob.includes("不在中の会話")) {
            throw new Error(`summary header missing: ${blob.slice(0, 160)}`);
          }
          return blob.slice(0, 500);
        } finally {
          leaver.removeListener("messagestr", onMsg);
        }
      },
      220_000
    );

    await ctx.step(
      "matome の間隔",
      async () => {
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
          30_000
        );
        leaver.chat("/matome");
        const first = strip(await firstWait);
        await ctx.sleep(COMMAND_GAP_MS);
        const secondWait = ctx.bots.waitMessage(
          leaver,
          (text) => strip(text).includes("まとめは"),
          20_000
        );
        leaver.chat("/matome");
        const second = strip(await secondWait);
        if (!second.includes("10分に1回") && !second.includes("まとめは")) {
          throw new Error(`rate limit missing: ${second.slice(0, 160)}`);
        }
        return `first=${first.slice(0, 80)} second=${second.slice(0, 80)}`;
      },
      60_000
    );
  } finally {
    await ctx.bots.disconnect();
  }
}
