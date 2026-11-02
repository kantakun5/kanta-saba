// B-110b: villager coin buy and barter still settle after the capture-first reorder.
// One bot. Coins come from `fugujobs grant` (console). The smoke villager is spawned
// with `/fuguvillager spawn-smoke` (OP), then the Fugu GUI is clicked directly.
// Diamonds and coal are removed on the way out.

export const budgetMs = 8 * 60 * 1000;

const BOT = "fugubot1";
const COMMAND_GAP_MS = 11_000;
const GRANT_COINS = 1000;

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

function countItem(bot, name) {
  return bot.inventory
    .items()
    .filter((item) => item && item.name === name)
    .reduce((sum, item) => sum + item.count, 0);
}

function minorOf(text) {
  const match = strip(text).match(/([0-9]+)(?:\.([0-9]+))?/);
  if (!match) throw new Error(`no amount in: ${text}`);
  const whole = Number(match[1]);
  const frac = `${match[2] || ""}00`.slice(0, 2);
  return whole * 100 + Number(frac);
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

function vec(bot, x, y, z) {
  const Position = bot.entity.position.constructor;
  return new Position(x, y, z);
}

function itemCountAtLeast(bot, name, want) {
  const deadline = Date.now() + 10_000;
  return (async () => {
    while (Date.now() < deadline) {
      if (countItem(bot, name) >= want) return countItem(bot, name);
      await new Promise((resolve) => setTimeout(resolve, 200));
    }
    return countItem(bot, name);
  })();
}

export async function run(ctx) {
  let bot = null;
  let villager = null;
  let platform = null;
  let forceload = null;
  let window = null;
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
        if (balance < 70_000) {
          throw new Error(`balance ${balance} is too low for the purchases`);
        }
        return `${granted.slice(0, 160)} balance=${balance}`;
      },
      180_000
    );

    await ctx.step(
      "build villager platform",
      async () => {
        const spots = [
          [30000, 200, 30000],
          [30000, 160, 30000],
          [31000, 200, 31000],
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
        if (!spot) throw new Error("no clear spot for the villager");
        platform = { x1: spot.x - 2, y: spot.y - 1, z1: spot.z - 2, x2: spot.x + 4, z2: spot.z + 2 };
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

    let spawnText = "";
    let diamondPrice = 0;
    let barterCoal = 0;
    let barterCoins = 0;

    await ctx.step(
      "spawn smoke villager",
      async () => {
        await ctx.rcon.command(`op ${BOT}`);
        releaseOp = true;
        await ctx.sleep(500);
        const lines = [];
        const onMsg = (message) => lines.push(strip(message));
        bot.on("messagestr", onMsg);
        try {
          const first = await command(
            "/fuguvillager spawn-smoke",
            (text) => /spawn-smoke OK|permission|OP/.test(text),
            20_000
          );
          await ctx.sleep(1_500);
          spawnText = [first, ...lines].join("\n");
        } finally {
          bot.removeListener("messagestr", onMsg);
        }
        if (!spawnText.includes("spawn-smoke OK")) throw new Error(spawnText);
        const priceLine = spawnText.match(/expect minecraft:diamond = ([0-9]+(?:\.[0-9]+)?)/);
        if (!priceLine) throw new Error(`diamond price missing: ${spawnText.slice(0, 300)}`);
        diamondPrice = minorOf(priceLine[1]);
        const barterLine = spawnText.match(/barter minecraft:diamond[^\n]*/);
        if (barterLine) {
          const give = barterLine[0].match(/give=[A-Z_]+[^0-9]*([0-9]+)/);
          const coin = barterLine[0].match(/coin=([0-9]+(?:\.[0-9]+)?)/);
          if (give) barterCoal = Number(give[1]);
          if (coin) barterCoins = minorOf(coin[1]);
        }
        villager = await until(
          "villager entity",
          () =>
            bot.nearestEntity(
              (entity) =>
                entity &&
                String(entity.name || "").includes("villager") &&
                entity.position.distanceTo(bot.entity.position) < 6
            ),
          10_000
        );
        return `${spawnText.slice(0, 240)} diamond=${diamondPrice} barterCoal=${barterCoal} barterCoins=${barterCoins}`;
      },
      60_000
    );

    await ctx.step(
      "coin buy diamond",
      async () => {
        const beforeBalance = await balanceMinor();
        const beforeDiamonds = countItem(bot, "diamond");
        const open = new Promise((resolve, reject) => {
          const timer = setTimeout(() => reject(new Error("villager window timeout")), 15_000);
          bot.once("windowOpen", (win) => {
            clearTimeout(timer);
            resolve(win);
          });
        });
        await bot.activateEntity(villager);
        window = await open;
        const title = windowTitle(window);
        if (!title.includes("Fugu村人")) throw new Error(`unexpected window: ${title}`);
        const purchase = ctx.bots.waitMessage(
          bot,
          (text) => /購入完了|失敗|残高不足|売り切れ/.test(strip(text)),
          20_000
        );
        await bot.clickWindow(0, 0, 0);
        const line = strip(await purchase);
        if (!line.includes("購入完了")) throw new Error(line);
        await ctx.sleep(1_500);
        const afterBalance = await balanceMinor();
        if (afterBalance !== beforeBalance - diamondPrice) {
          throw new Error(
            `balance ${beforeBalance}->${afterBalance}, want -${diamondPrice}; chat=${line}`
          );
        }
        const diamonds = await itemCountAtLeast(bot, "diamond", beforeDiamonds + 1);
        if (diamonds < beforeDiamonds + 1) {
          throw new Error(`diamond count ${beforeDiamonds}->${diamonds}`);
        }
        return `${line.slice(0, 200)} balance ${beforeBalance}->${afterBalance}`;
      },
      90_000
    );

    await ctx.step(
      "barter coal for diamond",
      async () => {
        if (barterCoal <= 0) {
          return "barter quote not advertised; skipped";
        }
        await ctx.rcon.command(`give ${BOT} minecraft:coal ${Math.max(64, barterCoal)}`);
        await ctx.sleep(800);
        if (!bot.currentWindow) {
          const reopen = new Promise((resolve, reject) => {
            const timer = setTimeout(() => reject(new Error("villager window reopen timeout")), 15_000);
            bot.once("windowOpen", (win) => {
              clearTimeout(timer);
              resolve(win);
            });
          });
          await bot.activateEntity(villager);
          window = await reopen;
        }
        const beforeBalance = await balanceMinor();
        const beforeDiamonds = countItem(bot, "diamond");
        const beforeCoal = countItem(bot, "coal");
        const purchase = ctx.bots.waitMessage(
          bot,
          (text) => /交換完了|失敗|材料不足|売り切れ/.test(strip(text)),
          20_000
        );
        await bot.clickWindow(2, 0, 0);
        const line = strip(await purchase);
        if (!line.includes("交換完了")) throw new Error(line);
        const diamonds = await itemCountAtLeast(bot, "diamond", beforeDiamonds + 1);
        if (diamonds < beforeDiamonds + 1) {
          throw new Error(`barter diamond count ${beforeDiamonds}->${diamonds}`);
        }
        if (barterCoins > 0) {
          await ctx.sleep(1_500);
          const balance = await balanceMinor();
          if (balance !== beforeBalance - barterCoins) {
            throw new Error(`barter balance ${beforeBalance}->${balance}, want -${barterCoins}`);
          }
          return `${line.slice(0, 200)} coal ${beforeCoal}->${countItem(bot, "coal")} balance ${balance}`;
        }
        return `${line.slice(0, 200)} coal ${beforeCoal}->${countItem(bot, "coal")}`;
      },
      90_000
    );

    await ctx.step(
      "cleanup",
      async () => {
        try {
          if (window) await bot.closeWindow(window);
        } catch (err) {
          ctx.note(`close window: ${err.message}`);
        }
        if (villager) {
          await ctx.rcon.command(
            `execute in minecraft:overworld positioned ${platform.x1} ${platform.y + 1} ${platform.z1} run kill @e[type=minecraft:villager,distance=..8]`
          );
        }
        await ctx.rcon.command(`clear ${BOT}`);
        if (platform) {
          await ctx.rcon.command(
            `execute in minecraft:overworld run fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:air`
          );
        }
        if (forceload) {
          await ctx.rcon.command(
            `execute in minecraft:overworld run forceload remove ${forceload.x} ${forceload.z}`
          );
        }
        return "villager, items, platform removed";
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
      if (forceload) {
        await ctx.rcon.command(
          `execute in minecraft:overworld run forceload remove ${forceload.x} ${forceload.z}`
        );
      }
      if (platform) {
        await ctx.rcon.command(
          `execute in minecraft:overworld run fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:air`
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
