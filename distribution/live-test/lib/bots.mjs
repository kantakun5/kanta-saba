import mineflayer from "mineflayer";
import { rememberChat } from "./shots.mjs";

function plain(value) {
  if (value == null) return "";
  if (typeof value === "string") return value;
  try {
    return JSON.stringify(value);
  } catch {
    return String(value);
  }
}

function stripColor(text) {
  return text.replace(/§./g, "");
}

export function createBots({ host, port, profilesFolder }) {
  const bots = [];

  async function join(username, timeoutMs = 60_000) {
    if (!/^fugubot\d+$/.test(username)) {
      throw new Error(`refusing bot name: ${username}`);
    }
    const bot = mineflayer.createBot({
      host,
      port,
      username,
      version: "26.1",
      auth: "offline",
      disableChatSigning: true,
      checkTimeoutInterval: 60_000,
      hideErrors: false,
      profilesFolder,
    });
    bots.push(bot);
    rememberChat(bot);
    bot.on("resourcePack", () => {
      try {
        bot.acceptResourcePack();
      } catch {
        // optional pack
      }
    });

    await new Promise((resolve, reject) => {
      let settled = false;
      const timer = setTimeout(() => finish(new Error(`spawn timeout ${username}`)), timeoutMs);
      function finish(err) {
        if (settled) return;
        settled = true;
        clearTimeout(timer);
        bot.removeListener("error", onError);
        bot.removeListener("kicked", onKick);
        bot.removeListener("spawn", onSpawn);
        if (err) reject(err);
        else resolve();
      }
      function onError(err) {
        finish(err instanceof Error ? err : new Error(plain(err)));
      }
      function onKick(reason) {
        finish(new Error(`kicked ${username}: ${stripColor(plain(reason))}`));
      }
      function onSpawn() {
        finish(null);
      }
      bot.once("error", onError);
      bot.once("kicked", onKick);
      bot.once("spawn", onSpawn);
    });
    return bot;
  }

  function waitMessage(bot, predicate, timeoutMs) {
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        bot.removeListener("messagestr", onMsg);
        reject(new Error("chat timeout"));
      }, timeoutMs);
      function onMsg(message) {
        const text = stripColor(String(message ?? ""));
        if (predicate(text)) {
          clearTimeout(timer);
          bot.removeListener("messagestr", onMsg);
          resolve(text);
        }
      }
      bot.on("messagestr", onMsg);
    });
  }

  function state(bot) {
    const effects = {};
    const raw = bot.entity && bot.entity.effects ? bot.entity.effects : {};
    for (const [id, effect] of Object.entries(raw)) {
      effects[id] = {
        amplifier: effect && effect.amplifier,
        duration: effect && effect.duration,
      };
    }
    return {
      health: bot.health,
      food: bot.food,
      effects,
    };
  }

  async function disconnect() {
    const current = bots.splice(0, bots.length);
    for (const bot of current) {
      try {
        bot.quit("live-test done");
      } catch {
        try {
          bot.end();
        } catch {
          // already gone
        }
      }
    }
    if (current.length) {
      await new Promise((resolve) => setTimeout(resolve, 200));
    }
  }

  return { join, waitMessage, state, disconnect };
}
