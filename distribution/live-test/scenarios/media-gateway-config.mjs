// B-095. Bots have no Companion. This checks the server sent the gateway hint
// and shows the configured origin in chat. The Companion-side use is unit-tested
// and then checked by the user on a real client (docs/ops/VISUAL-CHECKS.md).
// The gateway is read from the verify server's FuguMediaBridge config. The
// value is not a secret. A production-looking FUGU_SERVER is refused.

import fs from "node:fs";
import path from "node:path";

const COMMAND_GAP_MS = 11_000;

export const budgetMs = 3 * 60 * 1000;

function joinPattern(name) {
  return new RegExp(`${name} joined the game|${name} がゲームに参加`);
}

function verifyGateway() {
  const home = process.env.FUGU_SERVER;
  if (!home) throw new Error("FUGU_SERVER is not set");
  if (home.includes("コピー")) throw new Error("refusing a production-looking path");
  const config = path.join(home, "plugins", "FuguMediaBridge", "config.yml");
  if (!fs.existsSync(config)) {
    throw new Error("plugins/FuguMediaBridge/config.yml is missing");
  }
  const text = fs.readFileSync(config, "utf8");
  const match = text.match(/^gateway-base-url:\s*["']?([^"'\r\n]+)["']?\s*$/m);
  if (!match) throw new Error("gateway-base-url is missing");
  return match[1].trim().replace(/\/$/, "");
}

function escapeRegExp(value) {
  return value.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
}

export async function run(ctx) {
  const gateway = verifyGateway();
  let bot1 = null;
  let configLine = "";
  await ctx.step(
    "join fugubot1 and receive media config",
    async () => {
      const joinWait = ctx.log.waitFor(joinPattern("fugubot1"), 90_000);
      const configWait = ctx.log.waitFor(
        new RegExp(`media config sent player=.*gateway=${escapeRegExp(gateway)}`),
        90_000
      );
      bot1 = await ctx.bots.join("fugubot1", 90_000);
      const line = await joinWait;
      configLine = await configWait;
      return `${line} | ${configLine.trim()}`;
    },
    120_000
  );

  await ctx.step(
    "show configured gateway",
    async () => {
      await ctx.sleep(COMMAND_GAP_MS);
      const heard = ctx.bots.waitMessage(
        bot1,
        (text) =>
          text.includes("MediaGateway probe") && text.includes(gateway),
        20_000
      );
      bot1.chat("/media status");
      const message = await heard;
      await ctx.shot(bot1, "media-gateway-config");
      return message;
    },
    40_000
  );

  if (!configLine.includes(`gateway=${gateway}`)) {
    throw new Error(`media config line has no gateway: ${configLine.trim()}`);
  }
}
