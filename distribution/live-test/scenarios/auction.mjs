// Timed chat auction. Announce 20s / bid 70s via overlays/auction-short.yml.
// Same-bot commands and chats stay 11s apart (server spam thresholds are 10s).
// A 0.5s double-chat would be kicked by chat-spam, so debounce is unit-tested only.

export const budgetMs = 16 * 60 * 1000;

export const configSwaps = [
  { target: "plugins/FuguAuction/config.yml", overlay: "overlays/auction-short.yml" },
];

const COMMAND_GAP_MS = 11_000;
const CHAT_GAP_MS = 11_000;
const ANNOUNCE_SEC = 20;
const BID_SEC = 70;
const EXTEND_AT_MS = 62_000;

function strip(text) {
  return String(text ?? "").replace(/§./g, "");
}

function parseBalance(text) {
  const match = strip(text).match(/残高=([0-9]+(?:\.[0-9]+)?)/);
  if (!match) throw new Error(`no balance in: ${strip(text)}`);
  return Number(match[1]);
}

function countItem(bot, name) {
  return bot.inventory
    .items()
    .filter((item) => item && item.name === name)
    .reduce((sum, item) => sum + item.count, 0);
}

function componentJson(msg) {
  try {
    return JSON.stringify(msg?.json ?? msg ?? {});
  } catch {
    return String(msg ?? "");
  }
}

function barTitle(bar) {
  const title = bar && bar.title;
  if (title == null) return "";
  const text = typeof title === "string" ? title : title.toString();
  return strip(text);
}

export async function run(ctx) {
  const lastCmd = new Map();
  const lastChat = new Map();
  let bot1 = null;
  let bot2 = null;
  let bot3 = null;
  let releaseOp = false;

  async function pauseUntil(map, key, gap) {
    const at = (map.get(key) || 0) + gap;
    const wait = at - Date.now();
    if (wait > 0) await ctx.sleep(wait);
    map.set(key, Date.now());
  }

  async function command(bot, text, pred, timeout = 20_000) {
    await pauseUntil(lastCmd, bot.username, COMMAND_GAP_MS);
    const heard = pred ? ctx.bots.waitMessage(bot, (line) => pred(strip(line)), timeout) : null;
    bot.chat(text);
    return heard ? strip(await heard) : "";
  }

  async function say(bot, text, pred, timeout = 20_000, earliest = 0) {
    const at = Math.max(earliest, (lastChat.get(bot.username) || 0) + CHAT_GAP_MS);
    const wait = at - Date.now();
    if (wait > 0) await ctx.sleep(wait);
    lastChat.set(bot.username, Date.now());
    const heard = pred ? ctx.bots.waitMessage(bot, (line) => pred(strip(line)), timeout) : null;
    bot.chat(text);
    return heard ? strip(await heard) : "";
  }

  async function balanceOf(bot) {
    const line = await command(bot, "/fugu balance", (text) => text.includes("の残高="));
    const value = parseBalance(line);
    ctx.note(`${bot.username} balance ${value}`);
    return value;
  }

  async function clearBot(bot) {
    await ctx.rcon.command(`clear ${bot.username}`);
    const deadline = Date.now() + 8_000;
    while (Date.now() < deadline) {
      if (bot.inventory.items().length === 0) {
        await ctx.sleep(300);
        if (bot.inventory.items().length === 0) return;
      }
      await ctx.sleep(200);
    }
    const left = bot.inventory.items().map((item) => item.name).join(",");
    throw new Error(`${bot.username} inventory not clear (${left})`);
  }

  async function waitCount(bot, name, min, timeout = 8_000) {
    const deadline = Date.now() + timeout;
    let have = 0;
    while (Date.now() < deadline) {
      have = countItem(bot, name);
      if (have >= min) return have;
      await ctx.sleep(200);
    }
    throw new Error(`${bot.username} ${name}=${have} want>=${min}`);
  }

  async function equip(bot, name) {
    await waitCount(bot, name, 1);
    const item = bot.inventory.items().find((stack) => stack && stack.name === name);
    await bot.equip(item, "hand");
    await ctx.sleep(400);
  }

  try {
    await ctx.step("enabled short windows", async () => {
      const line = await ctx.log.waitFor(/FuguAuction enabled tax=2% FLOOR treasuryShare=50% announceSec=20 bidSec=70/, 20_000);
      return line;
    }, 30_000);

    await ctx.step("join three bots", async () => {
      bot1 = await ctx.bots.join("fugubot1", 90_000);
      bot2 = await ctx.bots.join("fugubot2", 90_000);
      bot3 = await ctx.bots.join("fugubot3", 90_000);
      await ctx.sleep(3_000);
      return "fugubot1 fugubot2 fugubot3";
    }, 180_000);

    await ctx.step("fund bidder", async () => {
      releaseOp = true;
      await ctx.rcon.command("op fugubot1");
      await ctx.rcon.command("op fugubot2");
      await ctx.rcon.command("op fugubot3");
      await ctx.rcon.command("gamemode creative fugubot1");
      await ctx.rcon.command("gamemode creative fugubot2");
      await ctx.rcon.command("gamemode creative fugubot3");
      const runId = Date.now();
      for (let i = 1; i <= 8; i += 1) {
        const line = await command(
          bot2,
          `/fugu reward auc${runId}n${i}`,
          (text) => text.includes("reward ok"),
          20_000
        );
        if (line.includes("replay=true")) throw new Error(`reward replay: ${line}`);
      }
      const balance = await balanceOf(bot2);
      if (balance < 5) throw new Error(`bidder balance ${balance} < 5`);
      return `balance=${balance}`;
    }, 180_000);

    await ctx.step("reject filled bundle", async () => {
      await ctx.rcon.command("clear fugubot1");
      const left = ctx.log.waitFor(/fugubot1 left the game/, 20_000);
      bot1.quit("reset-inv");
      await left;
      bot1 = await ctx.bots.join("fugubot1", 60_000);
      await ctx.rcon.command("gamemode creative fugubot1");
      await ctx.sleep(1_500);
      const spec = 'minecraft:bundle[minecraft:bundle_contents=[{id:"minecraft:dirt",count:1}]]';
      let seen = false;
      for (let attempt = 1; attempt <= 4 && !seen; attempt += 1) {
        const reply = await ctx.rcon.command(`give fugubot1 ${spec}`);
        ctx.note(`bundle give ${attempt}: ${reply}`);
        const deadline = Date.now() + 3_000;
        while (Date.now() < deadline) {
          if (countItem(bot1, "bundle") >= 1) {
            seen = true;
            break;
          }
          await ctx.sleep(200);
        }
      }
      if (!seen) {
        const slots = bot1.inventory.slots
          .map((slot, index) => (slot ? `${index}:${slot.name}` : ""))
          .filter(Boolean)
          .join(",");
        throw new Error(`client never saw bundle (${slots || "empty"})`);
      }
      await equip(bot1, "bundle");
      const line = await command(
        bot1,
        "/auction sell 1",
        (text) =>
          text.includes("バンドル")
          || text.includes("シュルカー")
          || text.includes("秒後")
          || text.includes("手に"),
        20_000
      );
      if (line.includes("秒後")) throw new Error(`filled bundle was listed: ${line}`);
      if (line.includes("手に")) throw new Error(`bundle not in main hand: ${line}`);
      if (!line.includes("バンドル") && !line.includes("シュルカー")) {
        throw new Error(`bundle not rejected: ${line}`);
      }
      return line;
    }, 70_000);

    await ctx.step("reject filled bag", async () => {
      await clearBot(bot1);
      await ctx.rcon.command("give fugubot1 minecraft:dirt 1");
      const gave = await ctx.rcon.command("bag give fugubot1 common");
      ctx.note(`bag give: ${gave}`);
      await waitCount(bot1, "dirt", 1);
      await waitCount(bot1, "bundle", 1);
      await pauseUntil(lastCmd, bot1.username, COMMAND_GAP_MS);
      const opened = new Promise((resolve, reject) => {
        const timer = setTimeout(() => reject(new Error("bag window timeout")), 12_000);
        bot1.once("windowOpen", (window) => {
          clearTimeout(timer);
          resolve(window);
        });
      });
      bot1.chat("/bag");
      const window = await opened;
      const dirtSlot = window.slots.findIndex((slot) => slot && slot.name === "dirt");
      if (dirtSlot < 0) throw new Error("dirt missing from bag window");
      await bot1.clickWindow(dirtSlot, 0, 1);
      await ctx.sleep(600);
      bot1.closeWindow(window);
      await ctx.sleep(600);
      await equip(bot1, "bundle");
      const line = await command(
        bot1,
        "/auction sell 1",
        (text) => text.includes("バッグ") || text.includes("秒後") || text.includes("出品"),
        20_000
      );
      if (line.includes("秒後")) throw new Error(`filled bag was listed: ${line}`);
      if (!line.includes("内容入りバッグ")) throw new Error(`bag not rejected: ${line}`);
      return line;
    }, 60_000);

    let sellerStart = 0;
    let bidderStart = 0;
    let extendMark = 0;
    let won = "";

    await ctx.step("announce join disconnect bid extend settle", async () => {
      ctx.note("debounce live skipped: chat-spam-threshold-seconds=10 would kick; unit AuctionLogicTest");
      await clearBot(bot1);
      await clearBot(bot2);
      await ctx.rcon.command("item replace entity fugubot1 weapon.mainhand with minecraft:diamond");
      await waitCount(bot1, "diamond", 1);
      sellerStart = await balanceOf(bot1);
      bidderStart = await balanceOf(bot2);
      let joinMsg = null;
      const onJoinMsg = (msg, position) => {
        if (position === "game_info") return;
        const plain = strip(msg?.toString?.() ?? "");
        if (plain.includes("[参加する]")) joinMsg = msg;
      };
      bot2.on("message", onJoinMsg);
      const announced = await command(
        bot1,
        "/auction sell 2",
        (text) =>
          text.includes("後に入札開始")
          || text.includes("が出品")
          || text.includes("手に")
          || text.includes("進行中")
          || text.includes("半角数字")
          || text.includes("使えません"),
        20_000
      );
      const joinDeadline = Date.now() + 5_000;
      while (!joinMsg && Date.now() < joinDeadline) await ctx.sleep(50);
      bot2.removeListener("message", onJoinMsg);
      if (!announced.includes("後に入札開始") && !announced.includes("が出品")) {
        throw new Error(`no announce: ${announced}`);
      }
      if (!joinMsg) throw new Error("announce had no [参加する] button");
      const joinRaw = componentJson(joinMsg);
      ctx.note(`join component ${joinRaw.slice(0, 900)}`);
      const cmdMatch = joinRaw.match(/\/?auction join/);
      if (!cmdMatch) throw new Error(`join click missing command: ${joinRaw.slice(0, 900)}`);
      if (!joinRaw.includes("クリックで参加")) {
        throw new Error(`join hover missing: ${joinRaw.slice(0, 900)}`);
      }
      let clickCmd = cmdMatch[0];
      if (clickCmd.startsWith("/")) clickCmd = clickCmd.slice(1);
      if (clickCmd !== "auction join") throw new Error(`unexpected click command ${clickCmd}`);
      await ctx.shot(bot1, "告知");
      const joined = await command(
        bot2,
        `/${clickCmd}`,
        (text) =>
          text.includes("参加しました")
          || text.includes("参加できません")
          || text.includes("参加済み")
          || text.includes("参加できるオークションがありません"),
        20_000
      );
      if (!joined.includes("参加しました")) throw new Error(joined);
      await ctx.shot(bot2, "参加後");
      const leftLog = ctx.log.waitFor(/fugubot2 left the game/, 20_000);
      bot2.quit("auction-rejoin");
      await leftLog;
      let barCreated = false;
      let barDeleted = false;
      const onBarCreate = (bar) => {
        const title = barTitle(bar);
        ctx.note(`boss create: ${title}`);
        if (title.includes("残り")) barCreated = true;
      };
      const onBarDelete = (bar) => {
        const title = barTitle(bar);
        ctx.note(`boss delete: ${title}`);
        if (title.includes("残り")) barDeleted = true;
      };
      bot3.on("bossBarCreated", onBarCreate);
      bot3.on("bossBarDeleted", onBarDelete);
      let hints = 0;
      const onHint = (message) => {
        if (strip(message).includes("入札は参加者だけです")) hints += 1;
      };
      bot3.on("messagestr", onHint);
      const started = ctx.bots.waitMessage(
        bot3,
        (text) => strip(text).includes("入札開始（残り"),
        (ANNOUNCE_SEC + 15) * 1000
      );
      const biddingStartWait = started.then(() => Date.now());
      const biddingStart = await biddingStartWait;
      bot2 = await ctx.bots.join("fugubot2", 60_000);
      await ctx.rcon.command("gamemode creative fugubot2");
      if (Date.now() - biddingStart > 35_000) {
        throw new Error("rejoin too late to bid inside the window");
      }
      await clearBot(bot2);
      const outsider = ctx.bots.waitMessage(bot2, (text) => strip(text).includes("77"), 15_000);
      const hintWait = (async () => {
        const deadline = Date.now() + 8_000;
        while (hints < 1 && Date.now() < deadline) await ctx.sleep(100);
        if (hints !== 1) throw new Error(`expected one outsider hint, got ${hints}`);
      })();
      await pauseUntil(lastChat, bot3.username, CHAT_GAP_MS);
      bot3.chat("77");
      const outsiderLine = strip(await outsider);
      await hintWait;
      ctx.note(`outsider chat: ${outsiderLine}`);
      const barDeadline = Date.now() + 8_000;
      while (!barCreated && Date.now() < barDeadline) {
        if ((bot3.bossBars || []).some((bar) => barTitle(bar).includes("残り"))) barCreated = true;
        else await ctx.sleep(200);
      }
      if (!barCreated) {
        const titles = (bot3.bossBars || []).map(barTitle).join(" | ");
        throw new Error(`boss bar missing during bidding (${titles || "none"})`);
      }
      const secondOutsider = (async () => {
        await pauseUntil(lastChat, bot3.username, CHAT_GAP_MS);
        const seen = ctx.bots.waitMessage(bot2, (text) => strip(text).includes("3.5"), 20_000);
        bot3.chat("3.5");
        const line = strip(await seen);
        await ctx.sleep(1_000);
        if (hints !== 1) throw new Error(`outsider hint repeated: ${hints} after ${line}`);
        return line;
      })();

      const leaked = [];
      const onLeak = (message) => leaked.push(strip(message));
      bot3.on("messagestr", onLeak);
      const seen = [];
      const onAny = (message) => seen.push(strip(message));
      bot2.on("messagestr", onAny);
      let first;
      try {
        first = await say(bot2, "2", (text) => text.includes("で最高値"), 20_000);
      } catch (err) {
        throw new Error(`${err.message}; bot2 saw: ${seen.join(" || ")}`);
      } finally {
        bot2.removeListener("messagestr", onAny);
      }
      await ctx.sleep(800);
      bot3.removeListener("messagestr", onLeak);
      if (leaked.some((line) => /<fugubot2>/.test(line) || /fugubot2:\s*2\b/.test(line))) {
        throw new Error(`bid leaked: ${leaked.join(" | ")}`);
      }
      if (!first.includes("2") || !first.includes("で最高値")) throw new Error(first);
      const outsiderAgain = await secondOutsider;
      ctx.note(`second outsider stayed public: ${outsiderAgain}`);
      await ctx.shot(bot2, "入札中");
      const after2 = await balanceOf(bot2);
      if (Math.abs(after2 - (bidderStart - 2)) > 0.05) {
        throw new Error(`after bid 2 balance ${after2} start ${bidderStart} (want -2, not a stuck hold)`);
      }

      const second = await say(bot2, "4", (text) => text.includes("で最高値"), 20_000);
      if (!second.includes("4")) throw new Error(second);
      const after4 = await balanceOf(bot2);
      if (Math.abs(after4 - (bidderStart - 4)) > 0.05) {
        throw new Error(`after bid 4 balance ${after4} start ${bidderStart} (want -4; -6 means old hold stuck)`);
      }

      const onExtend = (message) => {
        if (strip(message).includes("秒延長") && !extendMark) extendMark = Date.now();
      };
      bot2.on("messagestr", onExtend);
      bot3.on("messagestr", onExtend);
      const raised = await say(
        bot2,
        "5",
        (text) => text.includes("で最高値") || text.includes("秒延長"),
        25_000,
        biddingStart + EXTEND_AT_MS
      );
      await ctx.sleep(1_000);
      bot2.removeListener("messagestr", onExtend);
      bot3.removeListener("messagestr", onExtend);
      if (!extendMark) throw new Error(`no extension on late bid: ${raised}`);
      if (!raised.includes("秒延長")) throw new Error(`extension not on the high line: ${raised}`);
      const gotItem = ctx.bots.waitMessage(
        bot2,
        (text) => strip(text).includes("インベントリに入れました"),
        50_000
      );
      const settleChat = ctx.bots.waitMessage(
        bot3,
        (text) => strip(text).includes("落札"),
        50_000
      );
      const TAX_DEST = "税の半分は国庫へ、半分は消える";
      let taxDestLine = "";
      const onTaxDest = (message) => {
        const line = strip(message);
        if (line.includes(TAX_DEST)) taxDestLine = line;
      };
      bot3.on("messagestr", onTaxDest);
      const taxChat = ctx.bots.waitMessage(
        bot3,
        (text) => {
          const line = strip(text);
          return line.includes("税 ") && line.includes("出品者");
        },
        50_000
      );
      const settleLog = ctx.log.waitFor(/auction settle lot=\S+ capture=\S+ sink=\S+ taxMinor=\d+ netMinor=\d+/, 50_000);
      const leakedBad = [];
      const onBad = (message) => leakedBad.push(strip(message));
      bot3.on("messagestr", onBad);
      let badReply = "";
      try {
        badReply = await say(bot2, "2.5", (text) => text.includes("半角数字だけで"), 20_000);
      } finally {
        await ctx.sleep(400);
        bot3.removeListener("messagestr", onBad);
      }
      if (leakedBad.some((line) => line.includes("2.5"))) {
        throw new Error(`malformed bid leaked: ${leakedBad.join(" | ")}`);
      }
      if (!badReply.includes("半角数字だけで")) throw new Error(badReply);
      const extendShot = ctx.shot(bot2, "延長");
      won = strip(await settleChat);
      const taxLine = strip(await taxChat);
      if (!taxLine.includes(TAX_DEST)) {
        const destDeadline = Date.now() + 5_000;
        while (!taxDestLine && Date.now() < destDeadline) await ctx.sleep(100);
      }
      bot3.removeListener("messagestr", onTaxDest);
      if (!taxLine.includes(TAX_DEST) && !taxDestLine.includes(TAX_DEST)) {
        throw new Error(`tax destination missing: ${taxLine}`);
      }
      const itemLine = strip(await gotItem);
      const logged = await settleLog;
      const sinceExtend = Date.now() - extendMark;
      if (sinceExtend < 12_000) {
        throw new Error(`settled ${sinceExtend}ms after extension; +15s did not apply`);
      }
      await extendShot;
      const parsed = won.match(/落札\s+(\S+)\s+／\s+.+／\s+([0-9,]+)コイン/);
      const taxed = taxLine.match(/税\s+([0-9.]+)（(\d+)%）→\s*出品者\s+(\S+)\s+へ\s+([0-9.]+)コイン/);
      if (!parsed) throw new Error(`bad settle chat: ${won}`);
      if (!taxed) throw new Error(`bad tax chat: ${taxLine}`);
      if (!itemLine.includes("インベントリに入れました")) throw new Error(itemLine);
      if (parsed[1] !== "fugubot2") throw new Error(won);
      if (taxed[3] !== "fugubot1") throw new Error(taxLine);
      if (taxed[2] !== "2") throw new Error(taxLine);
      const barEnd = Date.now() + 8_000;
      while (!barDeleted && Date.now() < barEnd) {
        const still = (bot3.bossBars || []).some((bar) => barTitle(bar).includes("残り"));
        if (!still) {
          barDeleted = true;
          break;
        }
        await ctx.sleep(200);
      }
      if (!barDeleted) {
        const titles = (bot3.bossBars || []).map(barTitle).join(" | ");
        throw new Error(`boss bar still up after settle (${titles || "none"})`);
      }
      bot3.removeListener("bossBarCreated", onBarCreate);
      bot3.removeListener("bossBarDeleted", onBarDelete);
      bot3.removeListener("messagestr", onHint);
      await ctx.shot(bot2, "落札結果");
      const major = Number(String(parsed[2]).replace(/,/g, ""));
      const taxMajor = Number(taxed[1]);
      const netMajor = Number(taxed[4]);
      const taxMinor = Math.floor(major * 100 * 2 / 100);
      const netMinor = Math.round(major * 100) - taxMinor;
      if (!logged.includes(`taxMinor=${taxMinor}`) || !logged.includes(`netMinor=${netMinor}`)) {
        throw new Error(`log ${logged} != tax ${taxMinor} net ${netMinor}`);
      }
      if (logged.includes("sink=none") || !logged.includes("capture=")) {
        throw new Error(logged);
      }
      if (/treasuryMinor=/.test(logged) && !logged.includes(`treasuryMinor=${Math.floor(taxMinor / 2)}`)) {
        throw new Error(`treasury share ${logged} != floor(${taxMinor}/2)`);
      }
      if (Math.abs(taxMajor - taxMinor / 100) > 0.001 || Math.abs(netMajor - netMinor / 100) > 0.001) {
        throw new Error(`chat tax/net ${won}`);
      }
      const sellerEnd = await balanceOf(bot1);
      const bidderEnd = await balanceOf(bot2);
      if (Math.abs(sellerEnd - (sellerStart + netMinor / 100)) > 0.05) {
        throw new Error(`seller ${sellerStart} -> ${sellerEnd} want +${netMinor / 100}`);
      }
      if (Math.abs(bidderEnd - (bidderStart - major)) > 0.05) {
        throw new Error(`bidder ${bidderStart} -> ${bidderEnd} want -${major}`);
      }
      await waitCount(bot2, "diamond", 1);
      if (countItem(bot1, "diamond") !== 0) throw new Error("seller still holds the diamond");
      const destShown = taxLine.includes(TAX_DEST) ? "dest-inline" : "dest-next";
      return `${won} | ${taxLine} | ${destShown} | ${itemLine} | ${logged} | extendWait=${sinceExtend}`;
    }, 300_000);

    await ctx.step("no bid returns item", async () => {
      await clearBot(bot1);
      await ctx.rcon.command("item replace entity fugubot1 weapon.mainhand with minecraft:dirt");
      await waitCount(bot1, "dirt", 1);
      await command(bot1, "/auction sell 1", (text) => text.includes("後に入札開始"), 20_000);
      const back = await ctx.bots.waitMessage(
        bot1,
        (text) => strip(text).includes("入札なし"),
        (ANNOUNCE_SEC + BID_SEC + 20) * 1000
      );
      await waitCount(bot1, "dirt", 1);
      const logged = await ctx.log.waitFor(/auction return lot=\S+ reason=no-bid/, 15_000);
      return `${strip(back)} | ${logged}`;
    }, 150_000);

    await ctx.step("cancel during announce", async () => {
      await clearBot(bot1);
      await ctx.rcon.command("item replace entity fugubot1 weapon.mainhand with minecraft:cobblestone");
      await waitCount(bot1, "cobblestone", 1);
      await command(bot1, "/auction sell 1", (text) => text.includes("後に入札開始"), 20_000);
      const line = await command(bot1, "/auction cancel", (text) => text.includes("取り消しました"), 20_000);
      await waitCount(bot1, "cobblestone", 1);
      const logged = await ctx.log.waitFor(/auction return lot=\S+ reason=cancel/, 15_000);
      return `${line} | ${logged}`;
    }, 40_000);
  } finally {
    if (releaseOp) {
      for (const name of ["fugubot1", "fugubot2", "fugubot3"]) {
        try {
          await ctx.rcon.command(`gamemode survival ${name}`);
          await ctx.rcon.command(`deop ${name}`);
        } catch (err) {
          ctx.note(`deop ${name} failed: ${err.message}`);
        }
      }
    }
  }
}
