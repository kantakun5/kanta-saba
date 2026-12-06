// B-163: Verify /kasegi 5-tab earning guide GUI, /kasegi text, /menu slot 6 entry,
// item-theft protection, and FuguVillagerBridge + FuguCommandHub clean startup.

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
      "join bot",
      async () => {
        bot = await ctx.bots.join(BOT, 90_000);
        bot.physicsEnabled = false;
        await ctx.rcon.command(`gamemode survival ${BOT}`);
        await ctx.rcon.command(`clear ${BOT}`);
        return `joined ${BOT}`;
      },
      120_000
    );

    await ctx.step(
      "verify /menu slot 6 opens earning guide",
      async () => {
        const menuPromise = waitWindow((t) => t.includes("ふぐメニュー"));
        bot.chat("/menu");
        const menuWin = await menuPromise;
        const slot6 = menuWin.slots[6];
        if (!slot6 || slot6.name !== "book") {
          throw new Error(`expected book at /menu slot 6, got: ${slotText(slot6)}`);
        }
        const s6Text = slotText(slot6);
        if (!s6Text.includes("稼ぎ方ガイド")) {
          throw new Error(`/menu slot 6 missing label: ${s6Text}`);
        }
        const guidePromise = waitWindow((t) => t.includes("稼ぎ方ガイド"));
        await bot.clickWindow(6, 0, 0);
        const guideWin = await guidePromise;
        if (guideWin.inventoryStart !== 54) {
          throw new Error(`expected 54-slot guide GUI, got ${guideWin.inventoryStart}`);
        }
        bot.closeWindow(guideWin);
        await ctx.sleep(400);
        return `menu->guide ok slots=${guideWin.inventoryStart}`;
      },
      45_000
    );

    await ctx.step(
      "verify /kasegi all 5 tabs + zero spoilers + no item theft",
      async () => {
        const openPromise = waitWindow((t) => t.includes("稼ぎ方ガイド"));
        bot.chat("/kasegi");
        const win = await openPromise;
        const tabs = [
          { slot: 1, label: "序盤" },
          { slot: 2, label: "中盤" },
          { slot: 3, label: "上級" },
          { slot: 5, label: "毎日" },
          { slot: 6, label: "使い道" },
        ];
        for (const tab of tabs) {
          await bot.clickWindow(tab.slot, 0, 0);
          await ctx.sleep(350);
          const lantern = win.slots[49];
          const lanternStr = slotText(lantern);
          if (!lanternStr.includes(tab.label)) {
            throw new Error(`tab slot ${tab.slot} did not switch lantern to ${tab.label}: ${lanternStr}`);
          }
          for (let s = 0; s < 54; s++) {
            const txt = slotText(win.slots[s]);
            if (txt.includes("3D回転") || txt.includes("-10%")) {
              throw new Error(`spoiler leaked in tab ${tab.label} slot ${s}`);
            }
          }
        }
        // Attempt shift-click on a decorative slot to verify item theft is cancelled
        await bot.clickWindow(0, 0, 1);
        await ctx.sleep(250);
        // Close via barrier at slot 53
        await bot.clickWindow(53, 0, 0);
        await ctx.sleep(350);
        const stolen = bot.inventory.items().length;
        if (stolen !== 0) {
          throw new Error(`expected 0 stolen items, found ${stolen}`);
        }
        return "5 tabs verified, 0 spoilers, 0 stolen items";
      },
      45_000
    );

    await ctx.step(
      "verify /kasegi text output",
      async () => {
        const heard = ctx.bots.waitMessage(
          bot,
          (line) => strip(line).includes("稼ぎ方ガイド") || strip(line).includes("序盤"),
          15_000
        );
        bot.chat("/kasegi text");
        const msg = strip(await heard);
        return `text ok: ${msg.slice(0, 120)}`;
      },
      30_000
    );

    await ctx.step(
      "verify plugins enabled cleanly",
      async () => {
        const pluginsOut = strip(await ctx.rcon.command("plugins"));
        if (!pluginsOut.includes("FuguVillagerBridge") || !pluginsOut.includes("FuguCommandHub")) {
          throw new Error(`expected plugins missing: ${pluginsOut}`);
        }
        return "FuguVillagerBridge + FuguCommandHub active";
      },
      20_000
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
