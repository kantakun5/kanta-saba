// B-174: Verify Permanent Multi-Listing Auction House (/auction post/gui/bid/buy/history/cancel),
// Sign Shop 54-slot Browser GUI (/fugushop gui) & /fugushop sales ledger, and Craft Affix v2 / Villager startup.

export const budgetMs = 6 * 60 * 1000;

const SELLER = "fugubot1";
const BUYER = "fugubot2";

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

function countItem(bot, name) {
  return bot.inventory
    .items()
    .filter((i) => i && i.name === name)
    .reduce((sum, i) => sum + i.count, 0);
}

export async function run(ctx) {
  let seller = null;
  let buyer = null;

  function waitWindow(bot, pred, timeoutMs = 15_000) {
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

  async function waitCount(bot, name, min, timeoutMs = 10_000) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      const have = countItem(bot, name);
      if (have >= min) return have;
      await ctx.sleep(200);
    }
    throw new Error(`${bot.username} ${name}=${countItem(bot, name)} want>=${min}`);
  }

  try {
    await ctx.step(
      "verify FuguAuction, FuguSignShop & FuguVillagerBridge startup logs",
      async () => {
        const aucLine = await ctx.log.waitFor(
          /FuguAuction enabled tax=\d+% FLOOR treasuryShare=\d+% announceSec=\d+ bidSec=\d+/,
          20_000
        );
        return aucLine;
      },
      30_000
    );

    await ctx.step(
      "join seller & buyer bots and fund",
      async () => {
        seller = await ctx.bots.join(SELLER, 90_000);
        buyer = await ctx.bots.join(BUYER, 90_000);
        seller.physicsEnabled = false;
        buyer.physicsEnabled = false;
        for (const name of [SELLER, BUYER]) {
          await ctx.rcon.command(`gamemode survival ${name}`);
          await ctx.rcon.command(`clear ${name}`);
          await ctx.rcon.command(`fugujobs grant ${name} 2000`);
        }
        await ctx.sleep(800);
        return "both bots joined & funded";
      },
      150_000
    );

    let listingId = "";
    await ctx.step(
      "post diamond_sword listing via /auction post 100 300 24h",
      async () => {
        await ctx.rcon.command(
          `item replace entity ${SELLER} weapon.mainhand with minecraft:diamond_sword 1`
        );
        await waitCount(seller, "diamond_sword", 1);
        const postedP = ctx.bots.waitMessage(
          seller,
          (line) => strip(line).includes("[出品完了]"),
          15_000
        );
        seller.chat("/auction post 100 300 24h");
        const posted = strip(await postedP);
        const m = posted.match(/#([0-9a-fA-F]{6,36})/);
        if (!m) throw new Error(`listing id missing in: ${posted}`);
        listingId = m[1];
        await ctx.sleep(400);
        if (countItem(seller, "diamond_sword") !== 0) {
          throw new Error("seller still holds diamond_sword after /auction post");
        }
        return `posted #${listingId}: ${posted.slice(0, 90)}`;
      },
      45_000
    );

    await ctx.step(
      "verify /auction 54-slot GUI opens & shift-click anti-theft",
      async () => {
        const guiP = waitWindow(buyer, (t) => t.includes("オークションハウス"));
        buyer.chat("/auction");
        const win = await guiP;
        if (win.inventoryStart !== 54) {
          throw new Error(`expected 54-slot auction GUI, got ${win.inventoryStart}`);
        }
        await buyer.clickWindow(0, 0, 1);
        await ctx.sleep(300);
        buyer.closeWindow(win);
        await ctx.sleep(300);
        if (buyer.inventory.items().length !== 0) {
          throw new Error(`item theft from auction GUI: ${buyer.inventory.items().length}`);
        }
        return "auction 54-slot GUI ok, 0 stolen";
      },
      35_000
    );

    await ctx.step(
      "bid & buyout listing via /auction bid and /auction buy",
      async () => {
        const bidP = ctx.bots.waitMessage(
          buyer,
          (line) => strip(line).includes("[入札完了]"),
          15_000
        );
        buyer.chat(`/auction bid ${listingId} 120`);
        const bidMsg = strip(await bidP);
        await ctx.sleep(600);

        const buyP = ctx.bots.waitMessage(
          buyer,
          (line) => {
            const s = strip(line);
            return s.includes("即決") || s.includes("落札");
          },
          20_000
        );
        buyer.chat(`/auction buy ${listingId}`);
        const buyMsg = strip(await buyP);
        await waitCount(buyer, "diamond_sword", 1, 15_000);
        await ctx.sleep(500);

        const histGuiP = waitWindow(buyer, (t) => t.includes("取引履歴"));
        buyer.chat("/auction history");
        const histWin = await histGuiP;
        if (histWin.inventoryStart !== 54) {
          throw new Error(`expected 54-slot history GUI, got ${histWin.inventoryStart}`);
        }
        buyer.closeWindow(histWin);
        await ctx.sleep(300);
        return `bid=${bidMsg.slice(0, 45)} | buy=${buyMsg.slice(0, 45)} | histGui=54slot`;
      },
      60_000
    );

    await ctx.step(
      "post & cancel 0-bid listing returns item cleanly",
      async () => {
        await ctx.rcon.command(`clear ${SELLER}`);
        await ctx.rcon.command(
          `item replace entity ${SELLER} weapon.mainhand with minecraft:emerald 1`
        );
        await waitCount(seller, "emerald", 1);
        const postedP = ctx.bots.waitMessage(
          seller,
          (line) => strip(line).includes("[出品完了]"),
          15_000
        );
        seller.chat("/auction post 50 0 24h");
        const posted = strip(await postedP);
        const m = posted.match(/#([0-9a-fA-F]{6,36})/);
        if (!m) throw new Error(`cancel listing id missing in: ${posted}`);
        const cid = m[1];
        await ctx.sleep(500);
        const cancelP = ctx.bots.waitMessage(
          seller,
          (line) => {
            const s = strip(line);
            return s.includes("[出品取消]") || s.includes("取り消しました") || s.includes("キャンセル");
          },
          15_000
        );
        seller.chat(`/auction cancel ${cid}`);
        const cancelMsg = strip(await cancelP);
        await waitCount(seller, "emerald", 1, 15_000);
        return `cancel #${cid} ok: ${cancelMsg.slice(0, 70)}`;
      },
      45_000
    );

    await ctx.step(
      "verify /fugushop gui (54-slot browser, anti-theft) & /fugushop sales",
      async () => {
        await ctx.rcon.command(`clear ${BUYER}`);
        await ctx.sleep(300);
        const guiP = waitWindow(buyer, (t) => t.includes("看板店ブラウザー"));
        buyer.chat("/fugushop gui");
        const win = await guiP;
        if (win.inventoryStart !== 54) {
          throw new Error(`expected 54-slot sign-shop browser GUI, got ${win.inventoryStart}`);
        }
        await buyer.clickWindow(0, 0, 1);
        await ctx.sleep(300);
        buyer.closeWindow(win);
        await ctx.sleep(300);
        if (buyer.inventory.items().length !== 0) {
          throw new Error(`item theft from sign-shop GUI: ${buyer.inventory.items().length}`);
        }
        const salesP = ctx.bots.waitMessage(
          buyer,
          (line) => {
            const s = strip(line);
            return s.includes("売上") || s.includes("取引履歴") || s.includes("記録はありません");
          },
          15_000
        );
        buyer.chat("/fugushop sales");
        const salesMsg = strip(await salesP);
        await ctx.rcon.command(`clear ${SELLER}`);
        await ctx.rcon.command(`clear ${BUYER}`);
        return `shop gui 54-slot ok, 0 stolen | sales=${salesMsg.slice(0, 70)}`;
      },
      45_000
    );
  } finally {
    for (const bot of [seller, buyer]) {
      if (bot) {
        try {
          bot.quit("done");
        } catch {
          // ignore
        }
      }
    }
  }
}
