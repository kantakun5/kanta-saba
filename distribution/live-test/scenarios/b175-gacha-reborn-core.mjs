// B-175: Verify /gacha menu bottom row unification (/casino VIP Lounge + /gacha open10),
// multi-open up to 10x tickets, GOKUJO multi-open protection, /gacha classic, and 0 Fugu errors.

export const budgetMs = 5 * 60 * 1000;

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
      "verify FuguGacha enabled log",
      async () => {
        const line = await ctx.log.waitFor(
          /FuguGacha enabled \(reel\+shop\+chest\+craft9\+D-028\/031 \+ coinflip \+ blackjack=/,
          20_000
        );
        return line;
      },
      30_000
    );

    await ctx.step(
      "join bot & prepare survival inventory",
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
      "verify /gacha menu slot 19 (open10), slot 22 (/casino VIP Lounge) & anti-theft",
      async () => {
        const menuP = waitWindow((t) => t.includes("ガチャ"));
        bot.chat("/gacha");
        const menuWin = await menuP;
        if (menuWin.inventoryStart !== 27) {
          throw new Error(`expected 27-slot /gacha menu, got ${menuWin.inventoryStart}`);
        }
        const s19 = menuWin.slots[19];
        if (!s19 || !slotText(s19).includes("まとめて開封")) {
          throw new Error(`expected まとめて開封 at /gacha slot 19, got: ${slotText(s19)}`);
        }
        const s22 = menuWin.slots[22];
        if (!s22 || !slotText(s22).includes("カジノラウンジ")) {
          throw new Error(`expected カジノラウンジ at /gacha slot 22, got: ${slotText(s22)}`);
        }
        // Shift-click anti-theft attempt on filler slot 0
        await bot.clickWindow(0, 0, 1);
        await ctx.sleep(300);
        if (bot.inventory.items().length !== 0) {
          throw new Error(`item theft detected from /gacha menu: ${bot.inventory.items().length}`);
        }
        // Click slot 22 -> opens /casino VIP Lounge
        const casinoP = waitWindow((t) => t.includes("FUGU VIP CASINO"));
        await bot.clickWindow(22, 0, 0);
        const casinoWin = await casinoP;
        if (casinoWin.inventoryStart !== 54) {
          throw new Error(`expected 54-slot /casino hub, got ${casinoWin.inventoryStart}`);
        }
        bot.closeWindow(casinoWin);
        await ctx.sleep(400);
        return "slot19=open10 slot22->FUGU VIP CASINO ok, 0 stolen";
      },
      45_000
    );

    await ctx.step(
      "verify /gacha open10 common 5-ticket batch open & prize delivery",
      async () => {
        await ctx.rcon.command(`clear ${BOT}`);
        const gave = strip(await ctx.rcon.command(`gacha ticket give common 5 ${BOT}`));
        await ctx.sleep(600);
        const summaryP = ctx.bots.waitMessage(
          bot,
          (line) => {
            const s = strip(line);
            return s.includes("まとめ開封") && s.includes("×5連");
          },
          20_000
        );
        bot.chat("/gacha open10 common");
        const summaryLine = strip(await summaryP);
        await ctx.sleep(800);
        const itemCount = bot.inventory.items().reduce((sum, item) => sum + (item ? item.count : 0), 0);
        if (itemCount < 5) {
          throw new Error(`expected >=5 delivered prize items after 5-pull, got ${itemCount}`);
        }
        return `give=${gave.slice(0, 40)} | ${summaryLine} | invItems=${itemCount}`;
      },
      45_000
    );

    await ctx.step(
      "verify GOKUJO multi-open protection rejects /gacha open10 gokujo",
      async () => {
        await ctx.rcon.command(`clear ${BOT}`);
        await ctx.rcon.command(`gacha ticket give gokujo 2 ${BOT}`);
        await ctx.sleep(600);
        const rejectP = ctx.bots.waitMessage(
          bot,
          (line) => strip(line).includes("極上チケットはまとめて開封できません"),
          15_000
        );
        bot.chat("/gacha open10 gokujo");
        const rejectLine = strip(await rejectP);
        await ctx.sleep(500);
        const totalTickets = bot.inventory
          .items()
          .reduce((sum, item) => sum + (item ? item.count : 0), 0);
        if (totalTickets !== 2) {
          throw new Error(`expected 2 gokujo tickets untouched, got ${totalTickets}`);
        }
        return `gokujo blocked ok (${rejectLine.slice(0, 80)}) tickets=${totalTickets}`;
      },
      35_000
    );

    await ctx.step(
      "verify /gacha classic opens vanilla 27-slot menu",
      async () => {
        await ctx.sleep(1000);
        const classicP = waitWindow((t) => t.includes("ガチャ"));
        bot.chat("/gacha classic");
        const win = await classicP;
        if (win.inventoryStart !== 27) {
          throw new Error(`expected 27-slot classic menu, got ${win.inventoryStart}`);
        }
        bot.closeWindow(win);
        await ctx.sleep(300);
        await ctx.rcon.command(`clear ${BOT}`);
        return "classic 27-slot menu ok";
      },
      30_000
    );

    // B-279 D1 最小追記（既存ステップ・合否は不変）: A-3 まとめて開封 lore の動的化。
    // 所持チケットがある状態で slot 19 の文言に対象券種と所持数が含まれることだけを見る
    // （厳密な lore 文言は S1 の単体テストが正本。ここでは「対象」「5」の包含のみ）。
    await ctx.step(
      "verify B-279 A-3: /gacha slot 19 lore shows dynamic open10 target (ticket held)",
      async () => {
        await ctx.rcon.command(`clear ${BOT}`);
        await ctx.sleep(400);
        await ctx.rcon.command(`gacha ticket give common 5 ${BOT}`);
        await ctx.sleep(600);
        const menuP = waitWindow((t) => t.includes("ガチャ"));
        bot.chat("/gacha");
        const menuWin = await menuP;
        if (menuWin.inventoryStart !== 27) {
          throw new Error(`expected 27-slot /gacha menu, got ${menuWin.inventoryStart}`);
        }
        const s19 = slotText(menuWin.slots[19]);
        if (!s19.includes("まとめて開封")) {
          throw new Error(`expected まとめて開封 at /gacha slot 19, got: ${slotText(menuWin.slots[19])}`);
        }
        if (!s19.includes("対象") || !s19.includes("5")) {
          throw new Error(
            `expected dynamic open10 lore (対象 + held count 5) at slot 19, got: ${s19.slice(0, 300)}`
          );
        }
        bot.closeWindow(menuWin);
        await ctx.sleep(300);
        await ctx.rcon.command(`clear ${BOT}`);
        return "slot19 lore dynamic target ok";
      },
      30_000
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
