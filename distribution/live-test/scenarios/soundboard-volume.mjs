// B-087. Own volume and others volume. Does not stage the jar or start Paper.
//
// 1. /soundboard volume self 0 replies that the player's own horn is silent.
// 2. /soundboard volume others 0, then /soundboard volume shows みんなの音: 0.
// 3. The menu still lists クリーパーの点火 and ガストの叫び when the client parses slots.
// Hearing the split on a real client is left for the user (B-092).
// Player chat stays 11 seconds apart.

export const budgetMs = 6 * 60 * 1000;

const BOT = "fugubot1";
const COMMAND_GAP_MS = 11_000;
const SELF_MUTED = "自分の音を 0 にしました。自分の角笛は聞こえません";
const OTHERS_MUTED = "みんなの音を 0 にしました。ほかの人の角笛は聞こえません";
const SELF_100 = "自分の音を 100 にしました";
const OTHERS_100 = "みんなの音を 100 にしました";
const CREEPER = "クリーパーの点火";
const GHAST = "ガストの叫び";

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

function textOf(value) {
  if (value == null) return "";
  if (typeof value === "string") return value;
  if (typeof value.toString === "function") {
    const plain = value.toString();
    if (plain && plain !== "[object Object]") return plain;
  }
  try {
    return JSON.stringify(value);
  } catch {
    return String(value);
  }
}

function itemBlob(item) {
  if (!item) return "";
  return strip(`${item.name || ""} ${textOf(item.displayName)} ${textOf(item.customName)} ${textOf(item.nbt)}`);
}

export async function run(ctx) {
  let bot = null;
  let lastCommandAt = 0;

  ctx.note("not covered: whether a real client hears own and others at different loudness. Bots often drop the horn menu slots.");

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

  async function giveHorn() {
    bot.setQuickBarSlot(0);
    const specs = [
      'minecraft:goat_horn[minecraft:instrument="minecraft:ponder_goat_horn"]',
      "minecraft:goat_horn[instrument=minecraft:ponder_goat_horn]",
      "minecraft:goat_horn",
    ];
    let last = "";
    for (const spec of specs) {
      last = await rcon(`item replace entity ${BOT} hotbar.0 with ${spec} 1`);
      ctx.note(`horn ${spec}: ${last.slice(0, 160)}`);
      if (!/error|unknown|expected|incorrect|invalid|couldn't|could not|not a valid/i.test(last)) return;
    }
    throw new Error(`could not give a goat horn: ${last.slice(0, 180)}`);
  }

  try {
    await ctx.step(
      "plugin enabled",
      async () => {
        const line = await ctx.log.waitFor(/FuguSoundboard enabled/, 30_000);
        const plugins = await rcon("plugins");
        if (!plugins.includes("FuguSoundboard")) throw new Error(`plugins: ${plugins}`);
        return line.match(/FuguSoundboard enabled.*/)?.[0] || line;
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
      "own volume 0",
      async () => {
        const reply = await playerCommand(
          "/soundboard volume self 0",
          (line) => line.includes(SELF_MUTED) || line.includes("音量は 0〜100")
        );
        if (!reply.includes(SELF_MUTED)) throw new Error(reply);
        const shown = await playerCommand("/soundboard volume", (line) => line.includes("自分の音:"));
        if (!shown.includes("自分の音: 0")) throw new Error(shown);
        return shown;
      },
      40_000
    );

    await ctx.step(
      "others volume 0",
      async () => {
        const reply = await playerCommand(
          "/soundboard volume others 0",
          (line) => line.includes(OTHERS_MUTED) || line.includes("音量は 0〜100")
        );
        if (!reply.includes(OTHERS_MUTED)) throw new Error(reply);
        const shown = await playerCommand("/soundboard volume", (line) => line.includes("みんなの音:"));
        if (!shown.includes("みんなの音: 0")) throw new Error(shown);
        if (!shown.includes("自分の音: 0")) throw new Error(`own volume changed: ${shown}`);
        return shown;
      },
      40_000
    );

    await ctx.step(
      "scary sounds stay in the menu",
      async () => {
        await giveHorn();
        bot.setQuickBarSlot(0);
        await ctx.sleep(400);
        const wait = lastCommandAt + COMMAND_GAP_MS - Date.now();
        if (wait > 0) await ctx.sleep(wait);
        lastCommandAt = Date.now();
        const chat = [];
        const onMsg = (message) => chat.push(strip(message));
        bot.on("messagestr", onMsg);
        bot.chat("/soundboard");
        let window = null;
        const start = Date.now();
        try {
          while (Date.now() - start < 6_000) {
            window = bot.currentWindow;
            const title = window ? strip(textOf(window.title)) : "";
            if (title.includes("角笛サウンドボード")) break;
            if (chat.some((line) => line.includes("ヤギの角笛を手に持って"))) {
              throw new Error(chat.join(" | "));
            }
            await ctx.sleep(100);
          }
        } finally {
          bot.removeListener("messagestr", onMsg);
        }
        const title = window ? strip(textOf(window.title)) : "";
        if (!title.includes("角笛サウンドボード")) {
          throw new Error(`menu did not open; chat=${chat.join(" | ") || "(none)"}`);
        }
        const slots = window.slots || [];
        const horns = slots.filter((slot) => slot && slot.name === "goat_horn").length;
        const blobs = slots.map(itemBlob);
        const hasCreeper = blobs.some((text) => text.includes(CREEPER));
        const hasGhast = blobs.some((text) => text.includes(GHAST));
        if (hasCreeper && hasGhast) return `parsed horns=${horns}; ${CREEPER}; ${GHAST}`;
        if (horns >= 24) {
          throw new Error(`parsed ${horns} horns but missing scary names`);
        }
        ctx.note(`client parsed ${horns}/24 horns; custom instrument slots were dropped. Names stay in the unit test.`);
        return `title ok; client slots unparsed (${horns} horns)`;
      },
      40_000
    );
  } finally {
    if (bot) {
      try {
        if (bot.currentWindow) bot.closeWindow(bot.currentWindow);
      } catch {
        // already closed
      }
      try {
        await playerCommand(
          "/soundboard volume self 100",
          (line) => line.includes(SELF_100) || line.includes("音量は 0〜100")
        );
        await playerCommand(
          "/soundboard volume others 100",
          (line) => line.includes(OTHERS_100) || line.includes("音量は 0〜100")
        );
      } catch (err) {
        ctx.note(`volume reset: ${err.message}`);
      }
      try {
        await rcon(`clear ${BOT}`);
      } catch (err) {
        ctx.note(`clear: ${err.message}`);
      }
    }
  }
}
