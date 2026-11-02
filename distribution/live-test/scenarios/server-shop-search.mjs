// B-110d-1: server-shop search, quantity commands, and price breakdown.
// One bot. Search opens the existing GUI; buy/sell commands use the same settlement path.

export const budgetMs = 8 * 60 * 1000;

const BOT = process.env.FUGU_SHOP_BOT || "fugubot1";
const COMMAND_GAP_MS = 11_000;

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

function minorOf(text) {
  const match = strip(text).match(/([0-9]+)(?:\.([0-9]+))?/);
  if (!match) throw new Error(`no amount in: ${text}`);
  const whole = Number(match[1]);
  const frac = `${match[2] || ""}00`.slice(0, 2);
  return whole * 100 + Number(frac);
}

function countItem(bot, name) {
  return bot.inventory
    .items()
    .filter((item) => item && item.name === name)
    .reduce((sum, item) => sum + item.count, 0);
}

function textOf(value) {
  if (value == null) return "";
  if (typeof value === "string") return value;
  try {
    return JSON.stringify(value);
  } catch {
    return String(value);
  }
}

function itemBlob(item) {
  if (!item) return "";
  const parts = [item.name, textOf(item.displayName), textOf(item.customName), textOf(item.nbt)];
  if (item.components) parts.push(textOf(item.components));
  if (Array.isArray(item.lore)) parts.push(item.lore.map(textOf).join(" "));
  if (Array.isArray(item.customLore)) parts.push(item.customLore.map(textOf).join(" "));
  return strip(parts.join(" "));
}

function findItem(window, name) {
  const slots = window.slots || [];
  for (let i = 0; i < slots.length && i < 45; i += 1) {
    if (slots[i] && slots[i].name === name) return i;
  }
  return -1;
}

function materialSlots(window) {
  return (window.slots || [])
    .slice(0, 45)
    .filter((item) => item && item.name !== "barrier").length;
}

export async function run(ctx) {
  let bot = null;
  let window = null;
  let lastCmd = 0;

  async function pause() {
    const wait = lastCmd + COMMAND_GAP_MS - Date.now();
    if (wait > 0) await ctx.sleep(wait);
    lastCmd = Date.now();
  }

  async function command(text, pred, timeout = 20_000) {
    await pause();
    const heard = ctx.bots.waitMessage(bot, (line) => pred(strip(line)), timeout);
    bot.chat(text);
    return strip(await heard);
  }

  async function balanceMinor() {
    const line = await command("/fugu balance", (text) => text.includes("の残高="), 15_000);
    const match = line.match(/残高=([0-9]+(?:\.[0-9]+)?)/);
    if (!match) throw new Error(`balance missing: ${line}`);
    return minorOf(match[1]);
  }

  async function openWindowAfter(chatText, pred, timeout = 15_000) {
    const heard = ctx.bots.waitMessage(bot, (line) => pred(strip(line)), timeout);
    const opened = new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error("window timeout")), timeout);
      bot.once("windowOpen", (win) => {
        clearTimeout(timer);
        resolve(win);
      });
    });
    await pause();
    bot.chat(chatText);
    const line = strip(await heard);
    window = await opened;
    return line;
  }

  try {
    await ctx.step(
      "join and fund",
      async () => {
        bot = await ctx.bots.join(BOT, 90_000);
        bot.physicsEnabled = false;
        await ctx.rcon.command(`gamemode survival ${BOT}`);
        await ctx.rcon.command(`effect give ${BOT} minecraft:slow_falling 1000000 0 true`);
        await ctx.rcon.command(`effect give ${BOT} minecraft:resistance 1000000 4 true`);
        const granted = strip(await ctx.rcon.command(`fugujobs grant ${BOT} 3000`));
        if (!granted.includes("通します") && !granted.includes(BOT)) {
          throw new Error(`grant refused: ${granted}`);
        }
        const balance = await balanceMinor();
        if (balance < 250_000) throw new Error(`balance ${balance} is too low`);
        return `${granted.slice(0, 160)} balance=${balance}`;
      },
      180_000
    );

    await ctx.step(
      "search by Japanese alias and price breakdown",
      async () => {
        const line = await openWindowAfter(
          "/shop search ダイヤ",
          (text) => text.includes("検索: ダイヤ")
        );
        if (!line.includes("検索: ダイヤ")) throw new Error(line);
        const slot = findItem(window, "diamond");
        if (slot < 0) throw new Error(`diamond not found: ${materialSlots(window)} items`);
        const blob = itemBlob(window.slots[slot]);
        if (!blob.includes("内訳")) throw new Error(`breakdown missing: ${blob.slice(0, 300)}`);
        if (!blob.includes("買値") || !blob.includes("売値")) {
          throw new Error(`price labels missing: ${blob.slice(0, 300)}`);
        }
        if (!blob.includes("Oracle")) throw new Error(`Oracle missing: ${blob.slice(0, 300)}`);
        return `slot=${slot} lore=${blob.slice(0, 220)}`;
      },
      60_000
    );

    await ctx.step(
      "search by category name",
      async () => {
        if (window) await bot.closeWindow(window);
        const line = await openWindowAfter(
          "/shop search 鉱石",
          (text) => text.includes("検索: 鉱石")
        );
        const count = materialSlots(window);
        if (count < 5) throw new Error(`ore search items ${count} < 5`);
        if (!line.includes("検索: 鉱石")) throw new Error(line);
        return `items=${count}`;
      },
      60_000
    );

    await ctx.step(
      "buy quantity command",
      async () => {
        if (window) await bot.closeWindow(window);
        await ctx.rcon.command(`clear ${BOT}`);
        await ctx.sleep(500);
        const beforeBalance = await balanceMinor();
        const before = countItem(bot, "diamond");
        const line = await command(
          "/shop buy diamond 3",
          (text) => /購入:|購入できません|残高|空き|数量/.test(text),
          25_000
        );
        if (!line.includes("購入:")) throw new Error(line);
        const priceMatch = line.match(/[−-]([0-9]+(?:\.[0-9]+)?)/);
        if (!priceMatch) throw new Error(`buy total missing: ${line}`);
        const total = minorOf(priceMatch[1]);
        await ctx.sleep(1_000);
        const afterBalance = await balanceMinor();
        if (afterBalance !== beforeBalance - total) {
          throw new Error(`buy balance ${beforeBalance}->${afterBalance}, want -${total}`);
        }
        const after = countItem(bot, "diamond");
        if (after !== before + 3) throw new Error(`diamond ${before}->${after}, want +3`);
        return `bought 3 total=${total} balance=${afterBalance}`;
      },
      90_000
    );

    await ctx.step(
      "sell quantity command",
      async () => {
        const beforeBalance = await balanceMinor();
        const before = countItem(bot, "diamond");
        const line = await command(
          "/shop sell diamond 2",
          (text) => /売却:|買い取れません|持っていません|数量/.test(text),
          25_000
        );
        if (!line.includes("売却:")) throw new Error(line);
        const priceMatch = line.match(/\+([0-9]+(?:\.[0-9]+)?)/);
        if (!priceMatch) throw new Error(`sell total missing: ${line}`);
        const total = minorOf(priceMatch[1]);
        await ctx.sleep(1_000);
        const afterBalance = await balanceMinor();
        if (afterBalance !== beforeBalance + total) {
          throw new Error(`sell balance ${beforeBalance}->${afterBalance}, want +${total}`);
        }
        const after = countItem(bot, "diamond");
        if (after !== before - 2) throw new Error(`diamond ${before}->${after}, want -2`);
        return `sold 2 total=${total} balance=${afterBalance}`;
      },
      90_000
    );

    await ctx.step(
      "unknown search",
      async () => {
        if (window) await bot.closeWindow(window);
        const line = await openWindowAfter(
          "/shop search 存在しない",
          (text) => text.includes("検索: 存在しない")
        );
        const count = materialSlots(window);
        if (count !== 0) throw new Error(`unknown search items ${count} != 0`);
        if (!line.includes("検索: 存在しない")) throw new Error(line);
        return "0 items";
      },
      60_000
    );

    await ctx.step(
      "cleanup",
      async () => {
        if (window) await bot.closeWindow(window);
        await ctx.rcon.command(`clear ${BOT}`);
        return "items cleared";
      },
      30_000
    );
  } finally {
    try {
      if (window && bot) await bot.closeWindow(window);
    } catch (err) {
      ctx.note(`finally close: ${err.message}`);
    }
    try {
      if (bot) await ctx.rcon.command(`clear ${BOT}`);
    } catch (err) {
      ctx.note(`finally clear: ${err.message}`);
    }
  }
}
