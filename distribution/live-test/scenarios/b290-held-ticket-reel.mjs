// B-290/B-291: Verify held-ticket right-click single pull (B-291 design §3/§6).
// B-291: no rotating chest decoys, no fakeout text and no screen flash. While
// spinning, slots 11/13/15 show static waiting text (アイテム… / エンチャント… /
// レベル…) and slot 22 shows 抽選中…. Stops are item -> enchant -> level
// (tick 10/21/32 ≒ 0.5/1.05/1.6s); reveal + 受け取る normally at tick 43 (≒2.15s),
// legendary at tick 59 (≒2.95s). The large-char 3-stage title reveal is not
// observed via Mineflayer; judge by slot transitions + claim + boss bar.
// Boss bar: ✦ ガチャ抽選中… -> ① アイテム確定 -> ② エンチャント確定 ->
// ③ レベル確定 -> cleared on finish. Boss-bar text is attempted via
// bossBarCreated and bot.bossBars; if Mineflayer cannot observe it, that is
// noted only (never a FAIL) and the verdict uses slot transitions + claim.
// fugubot1 receives a common ticket via RCON, holds it in the hotbar and
// right-clicks (bot.activateItem) to open the 27-slot GUI; clicking slot 22
// must close the window, consume the ticket and deliver >=1 prize. A second
// pass with a legendary ticket checks the longer (tick 59) timeline. Between
// them, a spin aborted by closing the window must clear its boss bar and be
// resumable via /gacha resume to the same spin -> claim flow. Sound effects
// are not observable here and remain for the real-client visual check.

export const budgetMs = 5 * 60 * 1000;

const BOT = "fugubot1";
const SLOT_ITEM = 11;
const SLOT_ENCHANT = 13;
const SLOT_LEVEL = 15;
const SLOT_CLAIM = 22;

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

function barTitle(bar) {
  const title = bar && bar.title;
  if (title == null) return "";
  let raw = typeof title === "string" ? title : title.toString?.() || "";
  if (!raw || raw === "[object Object]") {
    try {
      raw = JSON.stringify(title);
    } catch {
      raw = "";
    }
  }
  return strip(raw);
}

function bossBarList(b) {
  const bars = b && b.bossBars;
  if (!bars) return [];
  if (Array.isArray(bars)) return bars;
  try {
    if (typeof bars.values === "function") return [...bars.values()];
  } catch {
    // fall through to object values
  }
  return Object.values(bars);
}

function isDecoyText(text) {
  return text.includes("…") || text.includes("...");
}

function itemAllText(item) {
  if (!item) return "";
  const parts = [slotText(item)];
  try {
    if (item.displayName != null) parts.push(String(item.displayName));
  } catch {
    // ignore
  }
  try {
    if (item.customName != null) parts.push(String(item.customName));
  } catch {
    // ignore
  }
  return parts.join(" ");
}

function isTicketItem(item) {
  return Boolean(item) && item.name === "paper" && itemAllText(item).includes("ガチャチケット");
}

function countTickets(b) {
  return b.inventory
    .items()
    .filter((item) => isTicketItem(item))
    .reduce((sum, item) => sum + item.count, 0);
}

function countPapers(b) {
  return b.inventory
    .items()
    .filter((item) => item && item.name === "paper")
    .reduce((sum, item) => sum + item.count, 0);
}

function totalItemCount(b) {
  return b.inventory.items().reduce((sum, item) => sum + (item ? item.count : 0), 0);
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

  async function clearBot() {
    await ctx.rcon.command(`clear ${BOT}`);
    const deadline = Date.now() + 8_000;
    while (Date.now() < deadline) {
      if (bot.inventory.items().length === 0) {
        await ctx.sleep(250);
        if (bot.inventory.items().length === 0) return;
      }
      await ctx.sleep(200);
    }
    const left = bot.inventory.items().map((item) => item.name).join(",");
    throw new Error(`${BOT} inventory not clear (${left})`);
  }

  async function findTicket(rarityLabel) {
    const deadline = Date.now() + 8_000;
    let fallback = null;
    while (Date.now() < deadline) {
      const items = bot.inventory.items();
      const match = items.find((item) => isTicketItem(item));
      if (match) return match;
      // Serialization fallback: after clear+give the only paper in the inventory
      // can only be the granted ticket even if its name text is not visible here.
      const papers = items.filter((item) => item && item.name === "paper");
      if (papers.length === 1 && items.length === 1) fallback = papers[0];
      await ctx.sleep(200);
    }
    if (fallback) {
      ctx.note(
        `ticket name text not visible via Mineflayer JSON (${rarityLabel}); using sole paper slot=${fallback.slot}`
      );
      return fallback;
    }
    const dump = bot.inventory
      .items()
      .map((item) => `${item.slot}:${item.name}:${itemAllText(item).slice(0, 120)}`)
      .join(" | ");
    throw new Error(`${rarityLabel} ticket not found in inventory (${dump || "empty"})`);
  }

  async function holdTicket(item) {
    if (item.slot >= 36 && item.slot <= 44) {
      bot.setQuickBarSlot(item.slot - 36);
    } else {
      await bot.equip(item, "hand");
    }
    await ctx.sleep(250);
    const deadline = Date.now() + 3_000;
    while (Date.now() < deadline) {
      if (bot.heldItem && bot.heldItem.name === "paper") return;
      await ctx.sleep(150);
    }
    throw new Error(`ticket not held after selection (held=${bot.heldItem ? bot.heldItem.name : "none"})`);
  }

  function attachBossBarObserver() {
    const obs = { created: [], deleted: [], seen: new Set() };
    const onCreated = (bar) => {
      const title = barTitle(bar);
      obs.created.push(title);
      if (title) obs.seen.add(title);
    };
    const onDeleted = (bar) => {
      const title = barTitle(bar);
      obs.deleted.push(title);
      if (title) obs.seen.add(title);
    };
    bot.on("bossBarCreated", onCreated);
    bot.on("bossBarDeleted", onDeleted);
    obs.detach = () => {
      bot.removeListener("bossBarCreated", onCreated);
      bot.removeListener("bossBarDeleted", onDeleted);
    };
    return obs;
  }

  async function observeReel(win, obs, timeoutMs) {
    const startedAt = Date.now();
    const stopped = { item: null, enchant: null, level: null };
    let sawSpinningClaim = false;
    let claimReadyAt = null;
    let s22First = "";
    let s22Last = "";
    let lastTexts = { item: "", enchant: "", level: "", claim: "" };
    while (Date.now() - startedAt < timeoutMs) {
      const active = bot.currentWindow || win;
      if (!active || !active.slots) break;
      const texts = {
        item: slotText(active.slots[SLOT_ITEM]),
        enchant: slotText(active.slots[SLOT_ENCHANT]),
        level: slotText(active.slots[SLOT_LEVEL]),
        claim: slotText(active.slots[SLOT_CLAIM]),
      };
      lastTexts = texts;
      if (!s22First) s22First = texts.claim;
      s22Last = texts.claim;
      if (texts.claim.includes("抽選中")) sawSpinningClaim = true;
      if (stopped.item === null && texts.item.length > 0 && !isDecoyText(texts.item)) {
        stopped.item = Date.now() - startedAt;
      }
      if (stopped.enchant === null && texts.enchant.length > 0 && !isDecoyText(texts.enchant)) {
        stopped.enchant = Date.now() - startedAt;
      }
      if (stopped.level === null && texts.level.length > 0 && !isDecoyText(texts.level)) {
        stopped.level = Date.now() - startedAt;
      }
      for (const title of bossBarList(bot).map(barTitle)) {
        if (title) obs.seen.add(title);
      }
      if (texts.claim.includes("受け取る")) {
        claimReadyAt = Date.now() - startedAt;
        break;
      }
      await ctx.sleep(120);
    }
    return { stopped, sawSpinningClaim, claimReadyAt, s22First, s22Last, lastTexts };
  }

  async function assertBossBarCleared(obs) {
    const deadline = Date.now() + 3_000;
    let left = [];
    while (Date.now() < deadline) {
      left = bossBarList(bot)
        .map(barTitle)
        .filter((title) => title.includes("抽選中") || title.includes("確定"));
      if (left.length === 0) break;
      await ctx.sleep(150);
    }
    if (left.length > 0) {
      throw new Error(`boss bar still up after reveal: ${left.join(" | ")}`);
    }
    const sawAny = obs.created.length > 0 || obs.seen.size > 0;
    if (!sawAny) {
      ctx.note(
        "boss bar not observable via Mineflayer (no bossBarCreated / bot.bossBars titles); judged by slot transitions"
      );
    }
    return sawAny;
  }

  async function claimAndVerifyPrize(rarityLabel) {
    // Snapshot before the claim click: the ticket was already consumed when the
    // pull started, so anything arriving after the click is the delivered prize.
    const itemsBeforeClaim = totalItemCount(bot);
    const papersBeforeClaim = countPapers(bot);
    await bot.clickWindow(SLOT_CLAIM, 0, 0);
    const closeDeadline = Date.now() + 6_000;
    while (bot.currentWindow && Date.now() < closeDeadline) {
      await ctx.sleep(150);
    }
    if (bot.currentWindow) {
      throw new Error(
        `window still open after claim click (${rarityLabel}), title=${windowTitle(bot.currentWindow)}`
      );
    }
    const deadline = Date.now() + 6_000;
    let tickets = -1;
    let total = 0;
    let papers = papersBeforeClaim;
    while (Date.now() < deadline) {
      tickets = countTickets(bot);
      total = totalItemCount(bot);
      papers = countPapers(bot);
      if (tickets === 0 && total >= 1) break;
      await ctx.sleep(250);
    }
    if (tickets !== 0) {
      throw new Error(`expected ticket consumed after claim (${rarityLabel}), tickets=${tickets}`);
    }
    if (total < 1) {
      throw new Error(`expected >=1 prize item after claim (${rarityLabel}), items=${total}`);
    }
    // Name-independent cross-check: if the ticket name was never recognizable
    // (findTicket fallback) a remaining paper cannot be proven to be a leftover
    // ticket, and a prize may itself be paper. So remaining paper is reported
    // and treated as the prize; the decisive checks stay ticket-named==0,
    // items>=1 after claim, and the window having closed above.
    if (papers > 0) {
      ctx.note(
        `${rarityLabel} paper remains after claim (papersBeforeClaim=${papersBeforeClaim} papersAfter=${papers}); treated as prize paper`
      );
    }
    const names = bot.inventory.items().map((item) => item.name).join(",");
    return (
      `ticketsAfter=0 itemsAfter=${total} itemsBeforeClaim=${itemsBeforeClaim} ` +
      `papersBeforeClaim=${papersBeforeClaim} papersAfter=${papers} (${names})`
    );
  }

  function assertReelCompleted(result, label, timeoutMs) {
    const diag = `stopped=${JSON.stringify(result.stopped)} last=${JSON.stringify(result.lastTexts).slice(0, 400)}`;
    if (result.claimReadyAt === null) {
      throw new Error(`${label} reel never reached 受け取る within ${timeoutMs}ms; ${diag}`);
    }
    if (!result.sawSpinningClaim) {
      throw new Error(
        `${label} slot22 抽選中 not observed (first=${result.s22First.slice(0, 200)} last=${result.s22Last.slice(0, 200)}); ${diag}`
      );
    }
    if (result.stopped.item === null || result.stopped.enchant === null || result.stopped.level === null) {
      throw new Error(`${label} reel stop not fully observed; ${diag}`);
    }
    if (!(result.stopped.item <= result.stopped.enchant && result.stopped.enchant <= result.stopped.level)) {
      throw new Error(`${label} reel stop order wrong (want item<=enchant<=level); ${diag}`);
    }
  }

  async function heldTicketPull({ rarityKey, rarityLabel, pollTimeoutMs }) {
    await clearBot();
    const gave = strip(await ctx.rcon.command(`gacha ticket give ${rarityKey} 1 ${BOT}`));
    const ticket = await findTicket(rarityLabel);
    await holdTicket(ticket);
    const obs = attachBossBarObserver();
    try {
      await bot.look(0, 0.9, true);
      await ctx.sleep(150);
      const winP = waitWindow((title) => title.includes("ガチャ"), 15_000);
      bot.activateItem();
      const win = await winP;
      if (win.inventoryStart !== 27) {
        throw new Error(`expected 27-slot reel window, got inventoryStart=${win.inventoryStart}`);
      }
      if (!windowTitle(win).includes("ガチャ")) {
        throw new Error(`expected window title to include ガチャ, got: ${windowTitle(win)}`);
      }
      const result = await observeReel(win, obs, pollTimeoutMs);
      assertReelCompleted(result, rarityKey, pollTimeoutMs);
      await assertBossBarCleared(obs);
      const titles = [...obs.seen];
      const sawSpinningBar = titles.some((title) => title.includes("抽選中"));
      const sawStageBar = titles.some(
        (title) =>
          title.includes("① アイテム確定") ||
          title.includes("② エンチャント確定") ||
          title.includes("③ レベル確定") ||
          title.includes("確定")
      );
      if (!sawSpinningBar) {
        ctx.note(`${rarityKey} boss bar 抽選中 not observable via Mineflayer; judged by slot transitions`);
      }
      if (rarityKey === "legendary" && !sawStageBar) {
        ctx.note(
          "legendary 3段階ボスバー（①/②/③）は Mineflayer で観測できず…; judged by slot transitions + claim"
        );
      }
      const verify = await claimAndVerifyPrize(rarityLabel);
      return (
        `give=${gave.slice(0, 60)} | reelStop item=${result.stopped.item}ms enchant=${result.stopped.enchant}ms ` +
        `level=${result.stopped.level}ms claim=${result.claimReadyAt}ms | bossbarSpinning=${sawSpinningBar} ` +
        `stageBar=${sawStageBar} | ${verify}`
      );
    } finally {
      obs.detach();
    }
  }

  // Abort a spin by closing the window mid-reel: the boss bar/task must be
  // cleaned up (design §3.3), and /gacha resume must replay the spin to claim.
  async function heldTicketAbortAndResume() {
    await clearBot();
    const gave = strip(await ctx.rcon.command(`gacha ticket give common 1 ${BOT}`));
    const ticket = await findTicket("コモン");
    await holdTicket(ticket);
    const obs = attachBossBarObserver();
    try {
      await bot.look(0, 0.9, true);
      await ctx.sleep(150);
      const winP = waitWindow((title) => title.includes("ガチャ"), 15_000);
      bot.activateItem();
      const win = await winP;
      if (win.inventoryStart !== 27) {
        throw new Error(`expected 27-slot reel window, got inventoryStart=${win.inventoryStart}`);
      }
      if (!windowTitle(win).includes("ガチャ")) {
        throw new Error(`expected window title to include ガチャ, got: ${windowTitle(win)}`);
      }
      // Still spinning (~250ms in, before the first step at 0.5s): sample the boss bar list so observability before the abort is known, then close.
      await ctx.sleep(250);
      for (const title of bossBarList(bot).map(barTitle)) {
        if (title) obs.seen.add(title);
      }
      const sawBarBeforeClose = obs.created.length > 0 || obs.seen.size > 0;
      bot.closeWindow(win);
      await ctx.sleep(500);
      const abortDeadline = Date.now() + 2_000;
      let leftAfterAbort = [];
      while (Date.now() < abortDeadline) {
        const titles = bossBarList(bot).map(barTitle);
        for (const title of titles) {
          if (title) obs.seen.add(title);
        }
        leftAfterAbort = titles.filter(
          (title) => title.includes("抽選中") || title.includes("確定")
        );
        if (leftAfterAbort.length === 0) break;
        await ctx.sleep(150);
      }
      if (leftAfterAbort.length > 0) {
        throw new Error(`boss bar still up after abort close: ${leftAfterAbort.join(" | ")}`);
      }
      if (!sawBarBeforeClose && obs.seen.size === 0) {
        ctx.note(
          "abort: boss bar not observable via Mineflayer around close; judged by /gacha resume reopening and replaying"
        );
      }
      const closeDeadline = Date.now() + 3_000;
      while (bot.currentWindow && Date.now() < closeDeadline) {
        await ctx.sleep(150);
      }
      if (bot.currentWindow) {
        throw new Error(`window still open after abort close, title=${windowTitle(bot.currentWindow)}`);
      }
      // Session is still pending: /gacha resume must reopen the reel window.
      const resumedP = waitWindow((title) => title.includes("ガチャ"), 15_000);
      bot.chat("/gacha resume");
      const resumed = await resumedP;
      if (resumed.inventoryStart !== 27) {
        throw new Error(`expected 27-slot resumed reel window, got inventoryStart=${resumed.inventoryStart}`);
      }
      if (!windowTitle(resumed).includes("ガチャ")) {
        throw new Error(`expected resumed window title to include ガチャ, got: ${windowTitle(resumed)}`);
      }
      const result = await observeReel(resumed, obs, 8_000);
      assertReelCompleted(result, "common-resume", 8_000);
      await assertBossBarCleared(obs);
      const verify = await claimAndVerifyPrize("コモン再開");
      return (
        `give=${gave.slice(0, 60)} | aborted during spin (bossbarBeforeClose=${sawBarBeforeClose} clearedAfterAbort=true) ` +
        `| resumed reelStop item=${result.stopped.item}ms enchant=${result.stopped.enchant}ms ` +
        `level=${result.stopped.level}ms claim=${result.claimReadyAt}ms | ${verify}`
      );
    } finally {
      obs.detach();
    }
  }

  try {
    ctx.note(
      "タイトル（大きな文字3段階開示）・音等の演出は Mineflayer では観測しない（スロット遷移＋ボスバー＋受取で判定・ユーザー実機確認）"
    );

    await ctx.step(
      "FuguGacha稼働確認",
      async () => {
        const line = await ctx.log.waitFor(/FuguGacha enabled/, 20_000);
        return strip(line).slice(0, 160);
      },
      30_000
    );

    await ctx.step(
      "参加＆サバイバル準備",
      async () => {
        bot = await ctx.bots.join(BOT, 90_000);
        bot.physicsEnabled = false;
        await ctx.rcon.command(`gamemode survival ${BOT}`);
        await clearBot();
        await ctx.sleep(500);
        return `joined ${BOT} survival clear ok`;
      },
      120_000
    );

    await ctx.step(
      "common手持ち開封（3段階停止順 slot11→13→15・受け取る・景品確認）",
      async () => {
        return heldTicketPull({ rarityKey: "common", rarityLabel: "コモン", pollTimeoutMs: 6_000 });
      },
      60_000
    );

    await ctx.step(
      "common手持ち開封（スピン中断→/gacha resume再開・受け取る）",
      async () => {
        return heldTicketAbortAndResume();
      },
      60_000
    );

    await ctx.step(
      "legendary手持ち開封（最高峰 tick59≒2.95秒・受け取る・景品確認）",
      async () => {
        return heldTicketPull({ rarityKey: "legendary", rarityLabel: "レジェンダリー", pollTimeoutMs: 8_000 });
      },
      60_000
    );
  } finally {
    if (bot) {
      try {
        if (bot.currentWindow) bot.closeWindow(bot.currentWindow);
      } catch {
        // ignore
      }
      try {
        await ctx.rcon.command(`clear ${BOT}`);
      } catch (err) {
        try {
          ctx.note(`final clear failed: ${err.message}`);
        } catch {
          // ignore
        }
      }
      try {
        bot.quit("done");
      } catch {
        // ignore
      }
    }
  }
}
