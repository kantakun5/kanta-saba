// B-080. Real FX is not required: /kabu admin fx sets a labeled test price.
// The harness can only overlay a config that already exists, so
// plugins/FuguMarket/config.yml must be on the verify server before this run
// (copy the jar default once if the plugin has never started).
// Player chat stays 11s apart. RCON sets the test price and the Jobs grant.

export const budgetMs = 8 * 60 * 1000;

export const configSwaps = [
  { target: "plugins/FuguMarket/config.yml", overlay: "overlays/market-verify.yml" },
];

const BOT = "fugubot1";
const COMMAND_GAP_MS = 11_000;

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

function parseBalance(text) {
  const match = strip(text).match(/残高=([0-9]+(?:\.[0-9]+)?)/);
  if (!match) throw new Error(`no balance in: ${strip(text)}`);
  return Number(match[1]);
}

function cents(value) {
  return Math.round(value * 100);
}

function windowTitle(window) {
  if (!window || window.title == null) return "";
  const title = window.title;
  if (typeof title === "string") return strip(title);
  try {
    return strip(JSON.stringify(title.json ?? title));
  } catch {
    return strip(String(title));
  }
}

export async function run(ctx) {
  const lastCmd = new Map();
  let bot = null;

  async function rcon(command) {
    return strip(await ctx.rcon.command(command));
  }

  async function pause() {
    const at = (lastCmd.get(BOT) || 0) + COMMAND_GAP_MS;
    const wait = at - Date.now();
    if (wait > 0) await ctx.sleep(wait);
    lastCmd.set(BOT, Date.now());
  }

  async function command(text, pred, timeout = 20_000) {
    await pause();
    const heard = pred ? ctx.bots.waitMessage(bot, (line) => pred(strip(line)), timeout) : null;
    bot.chat(text);
    return heard ? strip(await heard) : "";
  }

  async function balance() {
    const line = await command("/fugu balance", (text) => text.includes("の残高="));
    const value = parseBalance(line);
    ctx.note(`${BOT} balance ${value}`);
    return value;
  }

  async function waitWindow(ms = 15_000) {
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        bot.removeListener("windowOpen", onOpen);
        reject(new Error("kabu window timeout"));
      }, ms);
      function onOpen(window) {
        clearTimeout(timer);
        resolve(window);
      }
      bot.once("windowOpen", onOpen);
    });
  }

  try {
    await ctx.step("参加", async () => {
      bot = await ctx.bots.join(BOT);
      await ctx.sleep(1_000);
      return bot.username;
    }, 40_000);

    await ctx.step("残高を足す", async () => {
      let have = await balance();
      if (have >= 250) {
        ctx.note("already funded");
        return have;
      }
      const reply = await rcon(`fugujobs grant ${BOT} 400`);
      ctx.note(reply.slice(0, 180));
      if (!reply.includes("通します")) throw new Error(`grant refused: ${reply}`);
      const deadline = Date.now() + 50_000;
      while (Date.now() < deadline) {
        await ctx.sleep(500);
        const line = await command("/fugu balance", (text) => text.includes("の残高="));
        have = parseBalance(line);
        if (have >= 250) return have;
      }
      throw new Error(`balance stayed ${have}`);
    }, 120_000);

    await ctx.step("検証用のドル円", async () => {
      const reply = await rcon("kabu admin fx USDJPY 150");
      ctx.note(reply.slice(0, 180));
      if (!reply.includes("検証用の値段を入れた")) throw new Error(reply);
      return reply;
    }, 20_000);

    let beforeBuy = 0;
    await ctx.step("100買う", async () => {
      beforeBuy = await balance();
      const line = await command("/kabu buy USDJPY 100", (text) => text.includes("買った") || text.includes("上限") || text.includes("できません"));
      ctx.note(line);
      if (!line.includes("買った ドル円 100.00（手数料 0.50）")) throw new Error(line);
      const after = await balance();
      if (cents(after - beforeBuy) !== -10050) {
        throw new Error(`buy delta ${after - beforeBuy}`);
      }
      return line;
    }, 90_000);

    await ctx.step("値段を上げて売る", async () => {
      const reply = await rcon("kabu admin fx USDJPY 156");
      ctx.note(reply.slice(0, 180));
      if (!reply.includes("検証用の値段を入れた")) throw new Error(reply);
      const before = await balance();
      const line = await command("/kabu sell USDJPY 100", (text) => text.includes("売った") || text.includes("上限") || text.includes("できません"));
      ctx.note(line);
      if (!line.includes("受け取り 103.48")) throw new Error(line);
      if (!line.includes("利益 3.48")) throw new Error(line);
      const after = await balance();
      if (cents(after - before) !== 10348) throw new Error(`sell delta ${after - before}`);
      return line;
    }, 90_000);

    await ctx.step("空売りしない", async () => {
      const line = await command("/kabu sell USDJPY 100", (text) => text.includes("持ち分が足りません"));
      ctx.note(line);
      if (!line.includes("持ち分が足りません")) throw new Error(line);
      return line;
    }, 30_000);

    await ctx.step("一覧を開く", async () => {
      await pause();
      const pending = waitWindow();
      bot.chat("/kabu");
      const window = await pending;
      const title = windowTitle(window);
      ctx.note(title);
      if (!title.includes("株")) throw new Error(`title ${title}`);
      bot.closeWindow(window);
      return title;
    }, 30_000);

    await ctx.step("架空を買う", async () => {
      const line = await command("/kabu buy FUGU 100", (text) => text.includes("買った") || text.includes("できません"));
      ctx.note(line);
      if (!line.includes("買った ふぐ水産 100.00（手数料 0.50）")) throw new Error(line);
      return line;
    }, 40_000);

    ctx.note("real FX fetch is off in the overlay; USDJPY here is the admin test price");
  } finally {
    if (bot) {
      try {
        await ctx.rcon.command(`deop ${BOT}`);
      } catch {
        // already not op
      }
    }
  }
}
