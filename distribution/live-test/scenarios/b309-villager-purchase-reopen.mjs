// B-309: villager purchases reopened after the fail-closed period.
// Verifies the purchase gate is OPEN, one real chest-GUI purchase completes
// and is durably journaled as COMPLETED, and /shop claim reports no pending
// items. One bot (fugubot1) only; the temporary trader, sky platform,
// granted items and temporary OP are all removed again.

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

function assertGateOpen(text, label) {
  const out = strip(text);
  if (!/\bOPEN\b/.test(out) || /STOPPED_BY_CONFIG|FAIL_CLOSED_NO_JOURNAL/.test(out)) {
    throw new Error(`${label} is not OPEN: ${out.slice(0, 400)}`);
  }
  return out;
}

// Operator output may be phrased freely, but a refusal, a usage dump for an
// unknown subcommand, or a fail-closed journal must never pass as success.
// An empty body is tolerated here only because the strict OPEN status check
// and the real purchase below are the authoritative gate proofs.
function assertOperatorOutputUsable(text, label) {
  const out = strip(text);
  if (/FAIL_CLOSED_NO_JOURNAL|STOPPED_BY_CONFIG/.test(out)) {
    throw new Error(`${label} reports a closed purchase gate: ${out.slice(0, 400)}`);
  }
  if (/permission/i.test(out) || /権限|許可/.test(out)) {
    throw new Error(`${label} was refused: ${out.slice(0, 400)}`);
  }
  if (/\/fuguvillager\s*</.test(out) || /使い方/.test(out) || /unknown command|Unknown command/i.test(out)) {
    throw new Error(`${label} was not accepted as a subcommand: ${out.slice(0, 400)}`);
  }
  return out;
}

function orderLines(text) {
  return strip(text)
    .split(/\r?\n/)
    .map((line) => line.trim())
    .filter(Boolean);
}

function orderIds(text) {
  const ids = new Set();
  const re = /[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}/g;
  for (const match of String(text ?? "").matchAll(re)) ids.add(match[0].toLowerCase());
  return ids;
}

// Finds evidence that the order created by this purchase is journaled as
// COMPLETED, without assuming the exact orders-list line format: prefer a
// genuinely new line, then a new order id near a COMPLETED marker.
function findNewCompletedOrder(afterText, beforeText) {
  const after = strip(afterText);
  const before = strip(beforeText);
  const beforeLineSet = new Set(orderLines(before));
  const beforeIds = orderIds(before);
  for (const line of orderLines(after)) {
    if (beforeLineSet.has(line) || !line.includes("COMPLETED")) continue;
    const hasNewId = [...orderIds(line)].some((id) => !beforeIds.has(id));
    if (hasNewId || line.includes(BOT)) return line;
  }
  for (const line of orderLines(after)) {
    if (!line.includes("COMPLETED")) continue;
    for (const id of orderIds(line)) {
      if (!beforeIds.has(id)) return line;
    }
  }
  for (const id of orderIds(after)) {
    if (beforeIds.has(id)) continue;
    const at = after.toLowerCase().indexOf(id);
    const around = after.slice(Math.max(0, at - 400), at + 400);
    if (around.includes("COMPLETED")) return `order ${id} near: ${around.replace(/\s+/g, " ").trim().slice(0, 400)}`;
  }
  return null;
}

export async function run(ctx) {
  let bot = null;
  let trader = null;
  let window = null;
  let platform = null;
  let forceload = null;
  let releaseOp = false;
  let lastCmd = 0;
  let ordersAllBefore = "";
  let bought = null;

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
          throw new Error(`balance ${balance} is too low for the purchase`);
        }
        return `${granted.slice(0, 160)} balance=${balance}`;
      },
      180_000
    );

    await ctx.step(
      "verify purchase gate open via rcon",
      async () => {
        const status = assertGateOpen(
          await ctx.rcon.command("fuguvillager status"),
          "fuguvillager status"
        );
        ctx.note(`status: ${status.slice(0, 400)}`);
        const list = assertOperatorOutputUsable(
          await ctx.rcon.command("fuguvillager orders list"),
          "fuguvillager orders list"
        );
        ctx.note(`orders list: ${list.slice(0, 400)}`);
        const reconciled = assertOperatorOutputUsable(
          await ctx.rcon.command("fuguvillager orders reconcile"),
          "fuguvillager orders reconcile"
        );
        ctx.note(`orders reconcile: ${reconciled.slice(0, 400)}`);
        const errorMatch = reconciled.match(/(?:errors?|エラー)[=:\s]*([0-9]+)/i);
        if (errorMatch && Number(errorMatch[1]) > 0) {
          throw new Error(`orders reconcile reported errors: ${reconciled.slice(0, 400)}`);
        }
        const statusAgain = assertGateOpen(
          await ctx.rcon.command("fuguvillager status"),
          "fuguvillager status after reconcile"
        );
        ordersAllBefore = assertOperatorOutputUsable(
          await ctx.rcon.command("fuguvillager orders list --all"),
          "fuguvillager orders list --all (before purchase)"
        );
        ctx.note(`status after reconcile: ${statusAgain.slice(0, 400)}`);
        ctx.note(`orders --all before purchase: ${ordersAllBefore.slice(0, 400)}`);
        return `gate OPEN; reconcile output=${reconciled.slice(0, 160)}`;
      },
      90_000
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
        ctx.note(`food trader uuid=${trader.uuid || "?"} id=${trader.id} spawn=${uuid}`);
        await openTrader();
        const beforeBalance = await balanceMinor();
        const beforeBread = countItem(bot, "bread");
        const purchase = await buySlot(0);
        if (!purchase.line.includes("購入完了")) throw new Error(purchase.line);
        await ctx.sleep(1_200);
        const afterBalance = await balanceMinor();
        const delta = afterBalance - beforeBalance;
        // B-287 ch5/shop first-purchase lifetime reward (+600.00 = +60000 minor)
        // may be granted in the same window as this first purchase.
        if (delta === -purchase.priceMinor + 60_000) {
          ctx.note(
            `B-287 ch5/shop first-purchase reward +60000 applied with purchase: balance ${beforeBalance}->${afterBalance} delta=${delta}`
          );
        } else if (delta !== -purchase.priceMinor) {
          throw new Error(
            `balance ${beforeBalance}->${afterBalance} delta=${delta}, want -${purchase.priceMinor} or -${purchase.priceMinor}+60000`
          );
        }
        const bread = countItem(bot, "bread");
        if (bread <= beforeBread) {
          throw new Error(`bread did not increase ${beforeBread}->${bread}`);
        }
        bought = {
          priceMinor: purchase.priceMinor,
          line: purchase.line,
          item: "bread",
          beforeCount: beforeBread,
          afterCount: bread,
          beforeBalance,
          afterBalance,
        };
        return `${purchase.line.slice(0, 180)} price=${purchase.priceMinor} bread=${beforeBread}->${bread} balance=${beforeBalance}->${afterBalance}`;
      },
      180_000
    );

    await ctx.step(
      "shop claim with nothing pending",
      async () => {
        if (!bought) throw new Error("purchase step did not record a purchase");
        try {
          if (window) await bot.closeWindow(window);
          window = null;
        } catch (err) {
          ctx.note(`close window before claim: ${err.message}`);
        }
        const breadBeforeClaim = countItem(bot, bought.item);
        let claimLine = "";
        for (let attempt = 1; attempt <= 3; attempt++) {
          claimLine = await command(
            "/shop claim",
            (text) => /受け取|受取|保留|claim|決済処理の応答待ち|利用でき|使い方/.test(text),
            20_000
          );
          ctx.note(`claim attempt ${attempt}: ${claimLine.slice(0, 300)}`);
          if (!/決済処理の応答待ち/.test(claimLine)) break;
          await ctx.sleep(1_000);
        }
        if (/決済処理の応答待ち/.test(claimLine)) {
          throw new Error(`claim stayed in wire-wait state: ${claimLine}`);
        }
        if (/利用でき|使い方/.test(claimLine)) {
          throw new Error(`claim refused: ${claimLine}`);
        }
        if (/保留中の受取品・返却材料があります|空き枠を作って/.test(claimLine)) {
          throw new Error(`claim unexpectedly reports held items after an immediate delivery: ${claimLine}`);
        }
        const emptyGuidance =
          /(?:受け取|受取|保留|claim)[^\n]*(?:ありません|なし|対象なし|0\s*件)/.test(claimLine) ||
          /(?:ありません|なし)[^\n]*(?:受け取|受取|保留|claim)/.test(claimLine);
        if (!emptyGuidance) {
          throw new Error(`claim empty guidance not recognized: ${claimLine}`);
        }
        await ctx.sleep(500);
        const breadAfterClaim = countItem(bot, bought.item);
        if (breadAfterClaim !== breadBeforeClaim) {
          throw new Error(`claim with nothing pending changed items ${breadBeforeClaim}->${breadAfterClaim}`);
        }
        return claimLine.slice(0, 300);
      },
      150_000
    );

    await ctx.step(
      "verify completed order is journaled via rcon",
      async () => {
        await ctx.sleep(800);
        let lastOut = "";
        for (let attempt = 1; attempt <= 6; attempt++) {
          const out = assertOperatorOutputUsable(
            await ctx.rcon.command("fuguvillager orders list --all"),
            "fuguvillager orders list --all"
          );
          lastOut = out;
          const found = findNewCompletedOrder(out, ordersAllBefore);
          if (found) {
            ctx.note(`completed order evidence: ${found.slice(0, 400)}`);
            return found.slice(0, 400);
          }
          await ctx.sleep(1_000);
        }
        throw new Error(
          `no new COMPLETED order for this purchase in orders list --all: ${lastOut.slice(0, 500)}`
        );
      },
      90_000
    );

    await ctx.step(
      "cleanup",
      async () => {
        try {
          if (window) await bot.closeWindow(window);
          window = null;
        } catch (err) {
          ctx.note(`close window: ${err.message}`);
        }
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
          forceload = null;
        }
        await ctx.rcon.command(`clear ${BOT}`);
        await ctx.rcon.command(`effect clear ${BOT}`);
        return "trader, items, effects, platform removed";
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
      }
    } catch (err) {
      ctx.note(`finally kill trader: ${err.message}`);
    }
    try {
      if (platform) {
        await ctx.rcon.command(
          `execute in minecraft:overworld run fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:air`
        );
      }
    } catch (err) {
      ctx.note(`finally platform: ${err.message}`);
    }
    try {
      if (forceload) {
        await ctx.rcon.command(
          `execute in minecraft:overworld run forceload remove ${forceload.x} ${forceload.z}`
        );
      }
    } catch (err) {
      ctx.note(`finally forceload: ${err.message}`);
    }
    try {
      if (bot) await ctx.rcon.command(`clear ${BOT}`);
    } catch (err) {
      ctx.note(`finally clear: ${err.message}`);
    }
    try {
      if (bot) await ctx.rcon.command(`effect clear ${BOT}`);
    } catch (err) {
      ctx.note(`finally effect clear: ${err.message}`);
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
