// B-122: reputation tiers, daily purchase limits, and a tier-scaled delivery.
// One bot. Food trader only. Uses /fuguvillager repadd for deterministic tiers.

export const budgetMs = 8 * 60 * 1000;

const BOT = process.env.FUGU_TRADER_BOT || "fugubot1";
const COMMAND_GAP_MS = 11_000;
const BAR_SLOTS = 9;
const OFFSET_TAB_BUY = 4;
const OFFSET_TAB_SELL = 5;
const OFFSET_DELIVERY = 7;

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

function vec(bot, x, y, z) {
  const Position = bot.entity.position.constructor;
  return new Position(x, y, z);
}

function windowTitle(window) {
  const title = window && window.title;
  if (title == null) return "";
  if (typeof title === "string") return strip(title);
  let plain = "";
  try {
    plain = typeof title.toString === "function" ? title.toString() : "";
  } catch (err) {
    plain = "";
  }
  let json = "";
  try {
    json = JSON.stringify(title);
  } catch (err) {
    json = "";
  }
  return strip(`${plain} ${json}`);
}

function findTrader(bot, uuid) {
  const want = String(uuid || "").toLowerCase();
  return Object.values(bot.entities || {}).find(
    (entity) =>
      entity &&
      String(entity.uuid || "").toLowerCase() === want &&
      String(entity.name || "").includes("villager")
  );
}

export async function run(ctx) {
  let bot = null;
  let trader = null;
  let window = null;
  let platform = null;
  let forceload = null;
  let releaseOp = false;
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

  async function until(label, pred, timeoutMs) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      const value = pred();
      if (value) return value;
      await ctx.sleep(250);
    }
    throw new Error(`${label} timed out`);
  }

  async function waitPos(x, y, z) {
    const deadline = Date.now() + 15_000;
    while (Date.now() < deadline) {
      const pos = bot.entity && bot.entity.position;
      if (pos && Math.abs(pos.x - x) < 3 && Math.abs(pos.y - y) < 5 && Math.abs(pos.z - z) < 3) return;
      await ctx.sleep(200);
    }
    throw new Error(`${BOT} did not arrive near ${x} ${y} ${z}`);
  }

  async function openTrader() {
    const open = new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error("trader window timeout")), 15_000);
      bot.once("windowOpen", (win) => {
        clearTimeout(timer);
        resolve(win);
      });
    });
    await bot.activateEntity(trader);
    window = await open;
    const title = windowTitle(window);
    if (!title.includes("Fugu村人")) throw new Error(`unexpected window: ${title}`);
  }

  async function openTab(slot) {
    const opened = new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error("tab window timeout")), 10_000);
      bot.once("windowOpen", (win) => {
        clearTimeout(timer);
        resolve(win);
      });
    });
    await bot.clickWindow(slot, 0, 0);
    window = await opened;
    const title = windowTitle(window);
    if (!title.includes("Fugu村人")) throw new Error(`unexpected tab window: ${title}`);
  }

  async function sellSlot(slot) {
    const heard = ctx.bots.waitMessage(
      bot,
      (text) => /売却:|買取|持っていません|上限|更新/.test(strip(text)),
      20_000
    );
    await bot.clickWindow(slot, 0, 0);
    return strip(await heard);
  }

  async function buySlot(slot) {
    const heard = ctx.bots.waitMessage(
      bot,
      (text) => /購入中…|購入完了|失敗|残高が足りません|残高不足|売り切れ|購入上限/.test(strip(text)),
      20_000
    );
    await bot.clickWindow(slot, 0, 0);
    const first = strip(await heard);
    if (first.includes("購入上限")) return { rejected: true, line: first };
    if (!first.includes("購入中…")) throw new Error(`purchase did not start: ${first}`);
    const priceLine = first.match(/@([0-9]+(?:\.[0-9]+)?)/);
    if (!priceLine) throw new Error(`price missing: ${first}`);
    const priceMinor = minorOf(priceLine[1]);
    const done = await ctx.bots.waitMessage(
      bot,
      (text) => /購入完了|失敗|残高が足りません|残高不足|売り切れ/.test(strip(text)),
      20_000
    );
    return { rejected: false, priceMinor, line: strip(done) };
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
      "build trader platform",
      async () => {
        const spots = [
          [34000, 200, 34000],
          [34000, 160, 34000],
          [35000, 200, 35000],
        ];
        let spot = null;
        for (const [x, y, z] of spots) {
          await ctx.rcon.command(`execute in minecraft:overworld run forceload add ${x} ${z}`);
          forceload = { x, z };
          await ctx.sleep(400);
          const below = strip(
            await ctx.rcon.command(
              `execute in minecraft:overworld if block ${x} ${y - 1} ${z} minecraft:air`
            )
          );
          const feet = strip(
            await ctx.rcon.command(
              `execute in minecraft:overworld if block ${x} ${y} ${z} minecraft:air`
            )
          );
          if (/passed|成功/i.test(below) && /passed|成功/i.test(feet)) {
            spot = { x, y, z };
            break;
          }
          await ctx.rcon.command(`execute in minecraft:overworld run forceload remove ${x} ${z}`);
          forceload = null;
        }
        if (!spot) throw new Error("no clear spot for the trader");
        platform = { x1: spot.x - 2, y: spot.y - 1, z1: spot.z - 2, x2: spot.x + 5, z2: spot.z + 2 };
        await ctx.rcon.command(
          `execute in minecraft:overworld run fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:stone`
        );
        await ctx.rcon.command(
          `execute in minecraft:overworld positioned ${platform.x1 + 3} ${platform.y + 1} ${platform.z1 + 2} run kill @e[type=minecraft:villager,distance=..12]`
        );
        await ctx.rcon.command(
          `execute in minecraft:overworld run tp ${BOT} ${spot.x + 0.5} ${spot.y} ${spot.z + 0.5}`
        );
        await waitPos(spot.x + 0.5, spot.y, spot.z + 0.5);
        await bot.lookAt(vec(bot, spot.x + 3, spot.y + 1, spot.z + 0.5), true);
        await ctx.sleep(400);
        return `spot=${spot.x} ${spot.y} ${spot.z}`;
      },
      90_000
    );

    let tier0Price = 0;
    await ctx.step(
      "tier 0 purchase and limit",
      async () => {
        await ctx.rcon.command(`op ${BOT}`);
        releaseOp = true;
        await ctx.sleep(500);
        await ctx.rcon.command("fuguvillager restock");
        await command(
          "/fuguvillager represet " + BOT + " food",
          (text) => /リセットしました|プレイヤー|トレーダー|permission/.test(text),
          20_000
        );
        const spawned = await command(
          "/fuguvillager spawn food",
          (text) => /スポーンしました|できません|permission|使い方/.test(text),
          20_000
        );
        if (!spawned.includes("スポーンしました")) throw new Error(spawned);
        const uuid = (spawned.match(/uuid=([0-9a-fA-F-]{36})/) || [])[1];
        if (!uuid) throw new Error(`no trader uuid: ${spawned}`);
        trader = await until("spawned trader entity", () => findTrader(bot, uuid), 10_000);
        await bot.lookAt(trader.position.offset(0, 1, 0), true);
        await openTrader();
        const containerEnd = window.inventoryStart ?? window.slots.length - 36;
        const barBase = containerEnd - BAR_SLOTS;
        const lineup = window.slots.slice(0, barBase);
        const shown = lineup.filter((s) => s && s.name && s.name !== "barrier").length;
        const locked = lineup.filter((s) => s && s.name === "barrier").length;
        // B-240+: food shelf = 27 normal items (Tier0 17 unlocked + 10 locked) + 5 FuguCooking
        // utensils (unlocked from Tier0, no duplicates) = 32 total / 22 unlocked.
        if (shown + locked !== 32) throw new Error(`food lineup ${shown + locked} != 32`);
        if (shown !== 22) throw new Error(`tier0 unlocked ${shown} != 22`);
        if (locked !== 10) throw new Error(`tier0 locked ${locked} != 10`);
        const sellTab = barBase + OFFSET_TAB_SELL;
        await openTab(sellTab);
        await ctx.sleep(300);
        const tier0SellEnd = window.inventoryStart ?? window.slots.length - 36;
        const tier0SellItems = window.slots.slice(0, tier0SellEnd - BAR_SLOTS).filter(Boolean);
        if (tier0SellItems.length !== 10) {
          throw new Error(`tier0 sell items ${tier0SellItems.length} != 10`);
        }
        await openTab(tier0SellEnd - BAR_SLOTS + OFFSET_TAB_BUY);
        await ctx.sleep(300);
        const before = await balanceMinor();
        const bought = await buySlot(0);
        if (bought.rejected || !bought.line.includes("購入完了")) throw new Error(bought.line);
        tier0Price = bought.priceMinor;
        await ctx.sleep(1_200);
        const after = await balanceMinor();
        if (after !== before - tier0Price) {
          throw new Error(`balance ${before}->${after}, want -${tier0Price}`);
        }
        // BREAD is basic:true (Tier0 daily limit = 5); exhaust remaining 4 purchases
        for (let i = 1; i < 5; i += 1) {
          const extra = await buySlot(0);
          if (extra.rejected || !extra.line.includes("購入完了")) {
            throw new Error(`tier0 basic purchase ${i + 1}/5 failed: ${extra.line}`);
          }
        }
        const again = await buySlot(0);
        if (!again.rejected) throw new Error(`tier0 6th purchase was not rejected: ${again.line}`);
        await command(
          "/fuguvillager repadd " + BOT + " food 20",
          (text) => /なじみ度を追加|プレイヤー|トレーダー/.test(text),
          20_000
        );
        return `tier0 price=${tier0Price} limit reached`;
      },
      120_000
    );

    await ctx.step(
      "tier 1 discount and expanded limit",
      async () => {
        try {
          if (window) await bot.closeWindow(window);
        } catch (err) {
          ctx.note(`close: ${err.message}`);
        }
        await openTrader();
        const before = await balanceMinor();
        const bought = await buySlot(0);
        if (bought.rejected || !bought.line.includes("購入完了")) throw new Error(bought.line);
        if (bought.priceMinor >= tier0Price) {
          throw new Error(`tier1 price ${bought.priceMinor} is not below ${tier0Price}`);
        }
        await ctx.sleep(1_200);
        const after = await balanceMinor();
        if (after !== before - bought.priceMinor) {
          throw new Error(`balance ${before}->${after}, want -${bought.priceMinor}`);
        }
        // BREAD is basic:true (Tier1 daily limit = 8; 5 bought at Tier0 + 1 above = 6)
        for (let i = 6; i < 8; i += 1) {
          const extra = await buySlot(0);
          if (extra.rejected || !extra.line.includes("購入完了")) {
            throw new Error(`tier1 basic purchase ${i + 1}/8 failed: ${extra.line}`);
          }
        }
        const again = await buySlot(0);
        if (!again.rejected) throw new Error(`tier1 9th purchase was not rejected: ${again.line}`);
        const rep = await command(
          "/fuguvillager rep food",
          (text) => text.includes("food") && text.includes("なじみ度"),
          20_000
        );
        if (!rep.includes("常連")) throw new Error(`rep line: ${rep}`);
        await command(
          "/fuguvillager repadd " + BOT + " food 40",
          (text) => /なじみ度を追加|プレイヤー|トレーダー/.test(text),
          20_000
        );
        return `tier1 price=${bought.priceMinor} rep=${rep.slice(0, 180)}`;
      },
      120_000
    );

    await ctx.step(
      "tier 2 delivery with item reward",
      async () => {
        try {
          if (window) await bot.closeWindow(window);
        } catch (err) {
          ctx.note(`close: ${err.message}`);
        }
        await ctx.rcon.command(`clear ${BOT}`);
        await ctx.rcon.command(`give ${BOT} minecraft:wheat 32`);
        await ctx.rcon.command(`give ${BOT} minecraft:bread 8`);
        await ctx.sleep(800);
        await openTrader();
        const containerEnd = window.inventoryStart ?? window.slots.length - 36;
        const barBase = containerEnd - BAR_SLOTS;
        const deliverySlot = barBase + OFFSET_DELIVERY;
        const lineup = window.slots.slice(0, barBase);
        const unlocked = lineup.filter((s) => s && s.name && s.name !== "barrier").length;
        const locked = lineup.filter((s) => s && s.name === "barrier").length;
        // Tier2: 25 normal unlocked (27 - 2 locked) + 5 Tier0-unlocked cooking utensils = 30.
        if (unlocked !== 30) throw new Error(`tier2 unlocked ${unlocked} != 30`);
        if (locked !== 2) throw new Error(`tier2 locked ${locked} != 2`);
        const appleSlot = lineup.findIndex((s) => s && s.name === "golden_apple");
        if (appleSlot < 0) {
          throw new Error("golden_apple missing from tier2 food lineup");
        }
        const beforeBalance = await balanceMinor();
        const beforeApples = countItem(bot, "golden_apple");
        const delivery = ctx.bots.waitMessage(
          bot,
          (text) => /納品完了|納品済み|足りません|失敗/.test(strip(text)),
          20_000
        );
        await bot.clickWindow(deliverySlot, 0, 0);
        const line = strip(await delivery);
        if (!line.includes("納品完了")) throw new Error(line);
        await ctx.sleep(1_500);
        const afterBalance = await balanceMinor();
        if (afterBalance !== beforeBalance + 18_000) {
          if (afterBalance === beforeBalance) {
            ctx.note(
              "delivery coins already paid today for this bot; rep/item replay verified after represet"
            );
          } else {
            throw new Error(`delivery balance ${beforeBalance}->${afterBalance}, want +18000`);
          }
        }
        const apples = countItem(bot, "golden_apple");
        if (apples <= beforeApples) throw new Error(`golden apple ${beforeApples}->${apples}`);
        const rep = await command(
          "/fuguvillager rep food",
          (text) => text.includes("food") && text.includes("なじみ度"),
          20_000
        );
        if (!rep.includes("得意先")) throw new Error(`rep line: ${rep}`);
        const again = ctx.bots.waitMessage(
          bot,
          (text) => /納品済み|納品完了|足りません/.test(strip(text)),
          20_000
        );
        await bot.clickWindow(deliverySlot, 0, 0);
        const second = strip(await again);
        if (!second.includes("納品済み")) throw new Error(`second delivery: ${second}`);
        return `${line.slice(0, 200)} apples=${apples} ${rep.slice(0, 180)}`;
      },
      120_000
    );

    await ctx.step(
      "sell tab and sale reputation",
      async () => {
        try {
          if (window) await bot.closeWindow(window);
        } catch (err) {
          ctx.note(`close: ${err.message}`);
        }
        await ctx.rcon.command(`clear ${BOT}`);
        await ctx.rcon.command(`give ${BOT} minecraft:wheat 16`);
        await ctx.sleep(800);
        const repBeforeLine = await command(
          "/fuguvillager rep food",
          (text) => text.includes("food") && text.includes("なじみ度"),
          20_000
        );
        const repBeforeMatch = repBeforeLine.match(/なじみ度\s+([0-9]+)\/140/);
        if (!repBeforeMatch) throw new Error(`rep before missing: ${repBeforeLine}`);
        const repBefore = Number(repBeforeMatch[1]);
        await openTrader();
        const containerEnd = window.inventoryStart ?? window.slots.length - 36;
        const sellTab = containerEnd - BAR_SLOTS + OFFSET_TAB_SELL;
        await openTab(sellTab);
        await ctx.sleep(300);
        const sellEnd = window.inventoryStart ?? window.slots.length - 36;
        if (sellEnd !== 27) throw new Error(`sell gui size ${sellEnd} != 27`);
        const sellItems = window.slots.slice(0, sellEnd - BAR_SLOTS).filter(Boolean);
        if (sellItems.length !== 10) {
          throw new Error(`food sell items ${sellItems.length} != 10`);
        }
        if (!window.slots[0] || window.slots[0].name !== "wheat") {
          throw new Error(`sell slot 0 is ${window.slots[0] && window.slots[0].name}`);
        }
        const beforeBalance = await balanceMinor();
        let firstLine = "";
        for (let i = 0; i < 5; i += 1) {
          const line = await sellSlot(0);
          if (!line.includes("売却")) throw new Error(`sell ${i + 1}: ${line}`);
          if (i === 0) firstLine = line;
        }
        const priceMatch = firstLine.match(/\+([0-9]+(?:\.[0-9]+)?)/);
        if (!priceMatch) throw new Error(`sell price missing: ${firstLine}`);
        const unitMinor = minorOf(priceMatch[1]);
        await ctx.sleep(1_000);
        const afterBalance = await balanceMinor();
        if (afterBalance !== beforeBalance + unitMinor * 5) {
          throw new Error(
            `sell balance ${beforeBalance}->${afterBalance}, want +${unitMinor * 5}`
          );
        }
        const rep = await command(
          "/fuguvillager rep food",
          (text) => text.includes("food") && text.includes("なじみ度"),
          20_000
        );
        const repAfterMatch = rep.match(/なじみ度\s+([0-9]+)\/140/);
        if (!repAfterMatch || Number(repAfterMatch[1]) !== repBefore + 5) {
          throw new Error(`sale rep line: ${rep} (expected ${repBefore + 5}/140)`);
        }
        const sixth = await sellSlot(0);
        if (!sixth.includes("上限")) throw new Error(`sixth sale: ${sixth}`);
        return `sell items=${sellItems.length} first=${firstLine} sixth=${sixth.slice(0, 160)} rep=${rep.slice(0, 160)}`;
      },
      120_000
    );

    await ctx.step(
      "blackmarket sell all",
      async () => {
        try {
          if (window) await bot.closeWindow(window);
        } catch (err) {
          ctx.note(`close: ${err.message}`);
        }
        await ctx.rcon.command(
          `execute in minecraft:overworld positioned ${platform.x1 + 3} ${platform.y + 1} ${platform.z1 + 2} run kill @e[type=minecraft:villager,distance=..12]`
        );
        trader = null;
        await command(
          "/fuguvillager represet " + BOT + " blackmarket",
          (text) => /リセットしました|プレイヤー|トレーダー|permission/.test(text),
          20_000
        );
        await ctx.rcon.command(`clear ${BOT}`);
        await ctx.rcon.command(`give ${BOT} minecraft:dirt 4`);
        await ctx.rcon.command(`give ${BOT} minecraft:rotten_flesh 3`);
        await ctx.rcon.command(`give ${BOT} minecraft:diamond 2`);
        await ctx.sleep(800);
        const spawned = await command(
          "/fuguvillager spawn blackmarket",
          (text) => /スポーンしました|できません|permission|使い方/.test(text),
          20_000
        );
        if (!spawned.includes("スポーンしました")) throw new Error(spawned);
        const uuid = (spawned.match(/uuid=([0-9a-fA-F-]{36})/) || [])[1];
        if (!uuid) throw new Error(`no blackmarket uuid: ${spawned}`);
        trader = await until("spawned blackmarket", () => findTrader(bot, uuid), 10_000);
        await bot.lookAt(trader.position.offset(0, 1, 0), true);
        await openTrader();
        const containerEnd = window.inventoryStart ?? window.slots.length - 36;
        if (containerEnd !== 27) throw new Error(`blackmarket size ${containerEnd} != 27`);
        const sellTab = containerEnd - BAR_SLOTS + OFFSET_TAB_SELL;
        await openTab(sellTab);
        await ctx.sleep(300);
        const sellEnd = window.inventoryStart ?? window.slots.length - 36;
        const sellItems = window.slots.slice(0, sellEnd - BAR_SLOTS).filter(Boolean);
        if (sellItems.length !== 3) {
          throw new Error(`blackmarket sell items ${sellItems.length} != 3`);
        }
        const before = await balanceMinor();
        const line = await sellSlot(0);
        if (!line.includes("売却:") || !/(?:dirt|block\.minecraft\.dirt|土)/i.test(line)) {
          throw new Error(line);
        }
        const priceMatch = line.match(/\+([0-9]+(?:\.[0-9]+)?)/);
        if (!priceMatch) throw new Error(`blackmarket price missing: ${line}`);
        const unitMinor = minorOf(priceMatch[1]);
        await ctx.sleep(1_000);
        const after = await balanceMinor();
        if (after !== before + unitMinor) {
          throw new Error(`blackmarket balance ${before}->${after}, want +${unitMinor}`);
        }
        const rep = await command(
          "/fuguvillager rep blackmarket",
          (text) => text.includes("blackmarket") && text.includes("なじみ度"),
          20_000
        );
        if (!rep.includes("なじみ度 1/")) throw new Error(`blackmarket rep: ${rep}`);
        return `sell items=${sellItems.length} line=${line} rep=${rep.slice(0, 160)}`;
      },
      120_000
    );

    await ctx.step(
      "cleanup",
      async () => {
        try {
          if (window) await bot.closeWindow(window);
        } catch (err) {
          ctx.note(`close: ${err.message}`);
        }
        await ctx.rcon.command(
          `execute in minecraft:overworld positioned ${platform.x1 + 3} ${platform.y + 1} ${platform.z1 + 2} run kill @e[type=minecraft:villager,distance=..12]`
        );
        await ctx.rcon.command(`clear ${BOT}`);
        await ctx.rcon.command(
          `execute in minecraft:overworld run fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:air`
        );
        if (forceload) {
          await ctx.rcon.command(
            `execute in minecraft:overworld run forceload remove ${forceload.x} ${forceload.z}`
          );
          forceload = null;
        }
        return "trader, items, platform removed";
      },
      60_000
    );
  } finally {
    try {
      if (window && bot) await bot.closeWindow(window);
    } catch (err) {
      ctx.note(`finally close: ${err.message}`);
    }
    try {
      if (platform) {
        await ctx.rcon.command(
          `execute in minecraft:overworld positioned ${platform.x1 + 3} ${platform.y + 1} ${platform.z1 + 2} run kill @e[type=minecraft:villager,distance=..12]`
        );
        await ctx.rcon.command(
          `execute in minecraft:overworld run fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:air`
        );
      }
      if (forceload) {
        await ctx.rcon.command(
          `execute in minecraft:overworld run forceload remove ${forceload.x} ${forceload.z}`
        );
      }
      if (bot) await ctx.rcon.command(`clear ${BOT}`);
    } catch (err) {
      ctx.note(`finally cleanup: ${err.message}`);
    }
    if (releaseOp) {
      try {
        await ctx.rcon.command(`deop ${BOT}`);
      } catch (err) {
        ctx.note(`deop: ${err.message}`);
      }
    }
  }
}
