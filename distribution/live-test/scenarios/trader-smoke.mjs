// B-110c: fixed trader spawn, GUI purchase, and 02:00 stock reset.
// One bot. The food trader uses Oracle ×1.10; the potion trader uses an explicit price.
// Both traders are spawned by command only, then removed.

export const budgetMs = 8 * 60 * 1000;

const BOT = "fugubot1";
const COMMAND_GAP_MS = 11_000;
const GRANT_COINS = 3000;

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

  async function buySlot(slot) {
    const heard = ctx.bots.waitMessage(
      bot,
      (text) => /購入中…|購入完了|失敗|残高不足|売り切れ/.test(strip(text)),
      20_000
    );
    await bot.clickWindow(slot, 0, 0);
    const first = strip(await heard);
    if (!first.includes("購入中…")) throw new Error(`purchase did not start: ${first}`);
    const priceLine = first.match(/@([0-9]+(?:\.[0-9]+)?)/);
    if (!priceLine) throw new Error(`price missing: ${first}`);
    const priceMinor = minorOf(priceLine[1]);
    const done = await ctx.bots.waitMessage(
      bot,
      (text) => /購入完了|失敗|残高不足|売り切れ/.test(strip(text)),
      20_000
    );
    return { priceMinor, line: strip(done) };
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
        const granted = strip(await ctx.rcon.command(`fugujobs grant ${BOT} ${GRANT_COINS}`));
        if (!granted.includes("通します") && !granted.includes(BOT)) {
          throw new Error(`grant refused: ${granted}`);
        }
        const balance = await balanceMinor();
        if (balance < 200_000) {
          throw new Error(`balance ${balance} is too low for the purchases`);
        }
        return `${granted.slice(0, 160)} balance=${balance}`;
      },
      180_000
    );

    await ctx.step(
      "build trader platform",
      async () => {
        const spots = [
          [32000, 200, 32000],
          [32000, 160, 32000],
          [33000, 200, 33000],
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
        const filled = strip(
          await ctx.rcon.command(
            `execute in minecraft:overworld run fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:stone`
          )
        );
        await ctx.rcon.command(
          `execute in minecraft:overworld run tp ${BOT} ${spot.x + 0.5} ${spot.y} ${spot.z + 0.5}`
        );
        await waitPos(spot.x + 0.5, spot.y, spot.z + 0.5);
        await bot.lookAt(vec(bot, spot.x + 3, spot.y + 1, spot.z + 0.5), true);
        await ctx.sleep(400);
        return `${filled.slice(0, 120)} spot=${spot.x} ${spot.y} ${spot.z}`;
      },
      90_000
    );

    await ctx.step(
      "spawn food trader and buy bread",
      async () => {
        await ctx.rcon.command(`op ${BOT}`);
        releaseOp = true;
        await ctx.sleep(500);
        await ctx.rcon.command(
          `execute in minecraft:overworld positioned ${platform.x1 + 3} ${platform.y + 1} ${platform.z1 + 2} run kill @e[type=minecraft:villager,distance=..12]`
        );
        await ctx.sleep(800);
        const spawned = await command(
          "/fuguvillager spawn food",
          (text) => /スポーンしました|できません|permission|使い方/.test(text),
          20_000
        );
        if (!spawned.includes("スポーンしました")) throw new Error(spawned);
        const uuid = (spawned.match(/uuid=([0-9a-fA-F-]{36})/) || [])[1];
        if (!uuid) throw new Error(`no trader uuid: ${spawned}`);
        trader = await until(
          "spawned trader entity",
          () => findTrader(bot, uuid),
          10_000
        );
        await bot.lookAt(trader.position.offset(0, 1, 0), true);
        const beforeUses = strip(
          await ctx.rcon.command(`data get entity ${uuid} Offers.Recipes[0].uses`)
        );
        const beforeMax = strip(
          await ctx.rcon.command(`data get entity ${uuid} Offers.Recipes[0].maxUses`)
        );
        ctx.note(
          `nearest trader uuid=${trader.uuid || "?"} id=${trader.id} spawn=${uuid}`
        );
        ctx.note(`trader before uses=${beforeUses} max=${beforeMax}`);
        await openTrader();
        const beforeBalance = await balanceMinor();
        const beforeBread = countItem(bot, "bread");
        const bought = await buySlot(0);
        if (!bought.line.includes("購入完了")) throw new Error(bought.line);
        await ctx.sleep(1_200);
        const afterBalance = await balanceMinor();
        if (afterBalance !== beforeBalance - bought.priceMinor) {
          throw new Error(
            `balance ${beforeBalance}->${afterBalance}, want -${bought.priceMinor}`
          );
        }
        const bread = countItem(bot, "bread");
        if (bread < beforeBread + 8) {
          throw new Error(`bread ${beforeBread}->${bread}`);
        }
        const uses = strip(
          await ctx.rcon.command(`data get entity ${uuid} Offers.Recipes[0].uses`)
        );
        const maxUses = strip(
          await ctx.rcon.command(`data get entity ${uuid} Offers.Recipes[0].maxUses`)
        );
        for (let i = 0; i < 12; i++) {
          const sell = strip(
            await ctx.rcon.command(`data get entity ${uuid} Offers.Recipes[${i}].sell.id`)
          );
          if (/Found no elements/i.test(sell)) break;
          const use = strip(
            await ctx.rcon.command(`data get entity ${uuid} Offers.Recipes[${i}].uses`)
          );
          ctx.note(`offer[${i}] sell=${sell.slice(-80)} uses=${use.slice(-80)}`);
        }
        ctx.note(`trader after uses=${uses} max=${maxUses}`);
        if (!/:\s*1[b]?\b/.test(uses)) throw new Error(`uses after buy: ${uses}`);
        const restocked = await command(
          "/fuguvillager restock",
          (text) => /リセットしました|permission/.test(text),
          20_000
        );
        if (!restocked.includes("リセットしました")) throw new Error(restocked);
        await ctx.sleep(500);
        const usesAfter = strip(
          await ctx.rcon.command(`data get entity ${uuid} Offers.Recipes[0].uses`)
        );
        if (!/:\s*0[b]?\b/.test(usesAfter) && !/Found no elements/i.test(usesAfter)) {
          throw new Error(`uses after restock: ${usesAfter}`);
        }
        return `${bought.line.slice(0, 180)} price=${bought.priceMinor} bread=${bread} uses ${uses.trim()} -> ${usesAfter.trim()}`;
      },
      120_000
    );

    await ctx.step(
      "spawn potion trader and buy healing",
      async () => {
        try {
          if (window) await bot.closeWindow(window);
        } catch (err) {
          ctx.note(`close food window: ${err.message}`);
        }
        await ctx.rcon.command(
          `execute in minecraft:overworld positioned ${platform.x1 + 3} ${platform.y + 1} ${platform.z1 + 2} run kill @e[type=minecraft:villager,distance=..12]`
        );
        await ctx.sleep(500);
        const spawned = await command(
          "/fuguvillager spawn potion",
          (text) => /スポーンしました|できません|permission|使い方/.test(text),
          20_000
        );
        if (!spawned.includes("スポーンしました")) throw new Error(spawned);
        const uuid = (spawned.match(/uuid=([0-9a-fA-F-]{36})/) || [])[1];
        if (!uuid) throw new Error(`no potion trader uuid: ${spawned}`);
        trader = await until(
          "potion trader entity",
          () => findTrader(bot, uuid),
          10_000
        );
        await bot.lookAt(trader.position.offset(0, 1, 0), true);
        await openTrader();
        const beforeBalance = await balanceMinor();
        const beforePotions = countItem(bot, "potion");
        const bought = await buySlot(0);
        if (!bought.line.includes("購入完了")) throw new Error(bought.line);
        if (bought.priceMinor !== 150_000) {
          throw new Error(`potion price ${bought.priceMinor}, want 150000`);
        }
        await ctx.sleep(1_200);
        const afterBalance = await balanceMinor();
        if (afterBalance !== beforeBalance - 150_000) {
          throw new Error(`balance ${beforeBalance}->${afterBalance}, want -150000`);
        }
        const potions = countItem(bot, "potion");
        if (potions <= beforePotions) {
          throw new Error(`potion count ${beforePotions}->${potions}`);
        }
        return `${bought.line.slice(0, 180)} price=${bought.priceMinor} potions=${potions}`;
      },
      120_000
    );

    await ctx.step(
      "cleanup",
      async () => {
        try {
          if (window) await bot.closeWindow(window);
        } catch (err) {
          ctx.note(`close window: ${err.message}`);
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
        return "traders, items, platform removed";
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
