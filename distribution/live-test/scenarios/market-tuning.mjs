// B-083. Parent runs this. The implementation chat does not.
// Overlay: admin prices, cooldown 0, blackout 0, no automatic tick or FX fetch.
// Custom amount is a GUI sign, then a chat integer. /kabu admin band forces the daily edge.

export const budgetMs = 8 * 60 * 1000;

export const configSwaps = [
  { target: "plugins/FuguMarket/config.yml", overlay: "overlays/market-verify.yml" },
];

const BOT = "fugubot1";
const COMMAND_GAP_MS = 11_000;
const FUGU_SLOT = 12;
const BUY_CUSTOM_SLOT = 10;
const CONFIRM_YES = 13;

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

  function waitWindow(ms = 15_000) {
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

  async function click(slot) {
    await bot.clickWindow(slot, 0, 0);
  }

  try {
    await ctx.step("参加", async () => {
      bot = await ctx.bots.join(BOT);
      await rcon(`effect give ${BOT} minecraft:resistance 300 4 true`);
      await ctx.sleep(1_000);
      return bot.username;
    }, 40_000);

    await ctx.step("残高を足す", async () => {
      let have = parseBalance(await command("/fugu balance", (text) => text.includes("の残高=")));
      if (have >= 500) return have;
      const reply = await rcon(`fugujobs grant ${BOT} 800`);
      ctx.note(reply.slice(0, 180));
      if (!reply.includes("通します")) throw new Error(`grant refused: ${reply}`);
      const deadline = Date.now() + 50_000;
      while (Date.now() < deadline) {
        await ctx.sleep(500);
        have = parseBalance(await command("/fugu balance", (text) => text.includes("の残高=")));
        if (have >= 500) return have;
      }
      throw new Error(`balance stayed ${have}`);
    }, 120_000);

    await ctx.step("画面から250買う", async () => {
      await pause();
      const listPending = waitWindow();
      bot.chat("/kabu");
      const list = await listPending;
      const listTitle = windowTitle(list);
      ctx.note(listTitle);
      if (!listTitle.includes("株")) throw new Error(`list ${listTitle}`);
      const detailPending = waitWindow();
      await click(FUGU_SLOT);
      const detail = await detailPending;
      const detailTitle = windowTitle(detail);
      ctx.note(detailTitle);
      if (!detailTitle.includes("ふぐ")) throw new Error(`detail ${detailTitle}`);
      const asked = ctx.bots.waitMessage(bot, (line) => strip(line).includes("チャットに入力"), 15_000);
      await click(BUY_CUSTOM_SLOT);
      const prompt = strip(await asked);
      ctx.note(prompt);
      if (!prompt.includes("cancel")) throw new Error(prompt);
      const confirmPending = waitWindow();
      await command("250");
      const confirm = await confirmPending;
      const confirmTitle = windowTitle(confirm);
      ctx.note(confirmTitle);
      if (!confirmTitle.includes("確認")) throw new Error(`confirm ${confirmTitle}`);
      const bought = ctx.bots.waitMessage(bot, (line) => strip(line).includes("買った"), 20_000);
      const fee = ctx.bots.waitMessage(bot, (line) => strip(line).includes("国庫"), 20_000);
      await click(CONFIRM_YES);
      const buyLine = strip(await bought);
      const feeLine = strip(await fee);
      ctx.note(buyLine);
      ctx.note(feeLine);
      if (!buyLine.includes("買った ふぐ水産 250.00（手数料 1.25）")) throw new Error(buyLine);
      if (!feeLine.includes("手数料の半分は国庫へ、半分は消える")) throw new Error(feeLine);
      return buyLine;
    }, 90_000);

    await ctx.step("値幅の端で止める", async () => {
      const reply = await rcon("kabu admin band FUGU");
      ctx.note(reply.slice(0, 180));
      if (!reply.includes("値幅の端まで動かした")) throw new Error(reply);
      const line = await command("/kabu buy FUGU 100", (text) => text.includes("取引停止中") || text.includes("できません"));
      ctx.note(line);
      if (!line.includes("取引停止中")) throw new Error(line);
      if (!line.includes("02:00まで")) throw new Error(line);
      return line;
    }, 40_000);

    await ctx.step("為替は別の停止のまま", async () => {
      const set = await rcon("kabu admin fx USDJPY 150");
      ctx.note(set.slice(0, 180));
      if (!set.includes("検証用の値段を入れた")) throw new Error(set);
      const line = await command("/kabu buy USDJPY 100", (text) => text.includes("買った") || text.includes("止ま") || text.includes("できません"));
      ctx.note(line);
      if (!line.includes("買った ドル円 100.00")) throw new Error(line);
      if (line.includes("取引停止中")) throw new Error(line);
      return line;
    }, 40_000);

    await ctx.step("停止を消す", async () => {
      const reply = await rcon("kabu admin resume FUGU");
      ctx.note(reply.slice(0, 180));
      if (!reply.includes("取引停止を消した")) throw new Error(reply);
      const line = await command("/kabu buy FUGU 100", (text) => text.includes("買った") || text.includes("取引停止中") || text.includes("できません"));
      ctx.note(line);
      if (!line.includes("買った ふぐ水産 100.00")) throw new Error(line);
      return line;
    }, 40_000);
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
