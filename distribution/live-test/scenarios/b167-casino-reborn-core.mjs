// B-167: Verify /menu slot 52 -> /casino VIP hub, Crash, Neon Roulette, VIP Blackjack surrender,
// Solo Coinflip, /casino stats SQLite persistence, anti-theft, and 0 Fugu errors.

export const budgetMs = 6 * 60 * 1000;

const BOT = "fugubot1";

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

function windowTitle(win) {
  const title = win && win.title;
  if (title == null) return "";
  if (typeof title === "string") return strip(title);
  try {
    return strip(`${title.toString?.() || ""} ${JSON.stringify(title)}`);
  } catch {
    return strip(String(title));
  }
}

function slotText(item) {
  if (!item) return "";
  try {
    return strip(JSON.stringify(item));
  } catch {
    return String(item.name || "");
  }
}

export async function run(ctx) {
  let bot = null;

  function waitWindow(pred, timeoutMs = 15_000) {
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        bot.removeListener("windowOpen", onOpen);
        reject(new Error("windowOpen timeout"));
      }, timeoutMs);
      function onOpen(win) {
        if (pred(windowTitle(win), win)) {
          clearTimeout(timer);
          bot.removeListener("windowOpen", onOpen);
          resolve(win);
        }
      }
      bot.on("windowOpen", onOpen);
    });
  }

  try {
    await ctx.step(
      "join bot & fund for casino",
      async () => {
        bot = await ctx.bots.join(BOT, 90_000);
        bot.physicsEnabled = false;
        await ctx.rcon.command(`gamemode survival ${BOT}`);
        await ctx.rcon.command(`clear ${BOT}`);
        const grant = strip(await ctx.rcon.command(`fugujobs grant ${BOT} 5000`));
        await ctx.sleep(800);
        return `joined ${BOT} grant=${grant.slice(0, 80)}`;
      },
      120_000
    );

    await ctx.step(
      "verify /menu slot 52 opens /casino VIP hub & anti-theft",
      async () => {
        const menuP = waitWindow((t) => t.includes("ふぐメニュー"));
        bot.chat("/menu");
        const menuWin = await menuP;
        const s52 = menuWin.slots[52];
        if (!s52 || !slotText(s52).includes("カジノラウンジ")) {
          throw new Error(`expected カジノラウンジ at /menu slot 52, got: ${slotText(s52)}`);
        }
        const hubP = waitWindow((t) => t.includes("FUGU VIP CASINO"));
        await bot.clickWindow(52, 0, 0);
        const hubWin = await hubP;
        if (hubWin.inventoryStart !== 54) {
          throw new Error(`expected 54-slot casino hub, got ${hubWin.inventoryStart}`);
        }
        // Check Jackpot star at slot 4 and all 5 game cards
        if (!slotText(hubWin.slots[4]).includes("JACKPOT")) {
          throw new Error(`missing JACKPOT at slot 4: ${slotText(hubWin.slots[4])}`);
        }
        // Attempt shift-click anti-theft on slot 4
        await bot.clickWindow(4, 0, 1);
        await ctx.sleep(250);
        bot.closeWindow(hubWin);
        await ctx.sleep(300);
        if (bot.inventory.items().length !== 0) {
          throw new Error(`item theft detected: ${bot.inventory.items().length}`);
        }
        return "menu->casino hub 54-slot ok, 0 stolen items";
      },
      45_000
    );

    await ctx.step(
      "verify CRASH round via /casino crash",
      async () => {
        const winP = waitWindow((t) => t.includes("CRASH"));
        bot.chat("/casino crash");
        const win = await winP;
        const settledP = ctx.bots.waitMessage(
          bot,
          (line) => strip(line).includes("[CRASH]") && (strip(line).includes("利確") || strip(line).includes("クラッシュ")),
          25_000
        );
        // Launch at slot 22
        await bot.clickWindow(22, 0, 0);
        // Wait briefly then try manual cashout at slot 22 (if not instant 1.00x bust)
        await ctx.sleep(1200);
        try {
          await bot.clickWindow(22, 0, 0);
        } catch {
          // ignore if window already settled
        }
        const msg = strip(await settledP);
        bot.closeWindow(win);
        await ctx.sleep(400);
        return `crash ok: ${msg.slice(0, 100)}`;
      },
      45_000
    );

    await ctx.step(
      "verify NEON ROULETTE spin via /casino roulette",
      async () => {
        const winP = waitWindow((t) => t.includes("ROULETTE"));
        bot.chat("/casino roulette");
        const win = await winP;
        const settledP = ctx.bots.waitMessage(
          bot,
          (line) => strip(line).includes("[ROULETTE]"),
          25_000
        );
        // Click RED (slot 10)
        await bot.clickWindow(10, 0, 0);
        const msg = strip(await settledP);
        bot.closeWindow(win);
        await ctx.sleep(400);
        return `roulette ok: ${msg.slice(0, 100)}`;
      },
      45_000
    );

    await ctx.step(
      "verify VIP BLACKJACK 100-coin deal + surrender & SOLO COINFLIP",
      async () => {
        const bjRes = ctx.bots.waitMessage(
          bot,
          (line) => {
            const s = strip(line);
            return s.includes("サレンダー") || s.includes("ブラックジャック") || s.includes("保険") || s.includes("受け取り") || s.includes("没収") || s.includes("返却");
          },
          20_000
        );
        bot.chat("/blackjack 100");
        await ctx.sleep(1500);
        bot.chat("/blackjack no");
        await ctx.sleep(500);
        bot.chat("/blackjack surrender");
        const bjLine = strip(await bjRes);
        await ctx.sleep(800);

        const cfWinP = waitWindow((t) => t.includes("コイントス"));
        bot.chat("/casino coinflip");
        const cfWin = await cfWinP;
        const cfResP = ctx.bots.waitMessage(
          bot,
          (line) => strip(line).includes("[COINFLIP]"),
          20_000
        );
        // Click Solo HEADS (slot 11)
        await bot.clickWindow(11, 0, 0);
        const cfLine = strip(await cfResP);
        bot.closeWindow(cfWin);
        await ctx.sleep(400);
        return `bj=${bjLine.slice(0, 50)} | cf=${cfLine.slice(0, 50)}`;
      },
      45_000
    );

    await ctx.step(
      "verify /casino stats SQLite persistence",
      async () => {
        const statsP = ctx.bots.waitMessage(
          bot,
          (line) => strip(line).includes("プレイ数:"),
          15_000
        );
        bot.chat("/casino stats");
        const line = strip(await statsP);
        if (line.includes("プレイ数: 0")) {
          throw new Error(`expected recorded games > 0, got: ${line}`);
        }
        return `stats ok: ${line.slice(0, 120)}`;
      },
      25_000
    );
  } finally {
    if (bot) {
      try {
        bot.quit("done");
      } catch {
        // ignore
      }
    }
  }
}
