// B-292: Verify held-ticket right-click single pull without any chest UI.
// B-292 abolishes the 27-slot chest GUI entirely: right-clicking a held
// ticket must NOT open a window. The reveal is large staged titles plus a
// floating 3D ItemDisplay in front of the player (item 0.4s / enchant 0.85s /
// level tease 1.3s / level reveal normally 1.7s, legendary 2.2s), finishing
// normally at ~2.15s and for legendary at ~2.95s (legendary step asserts the
// accept-button timestamp at 2800..5000ms after right-click, which excludes
// the high-rarity 54-tick / ~2.65s timeline), with no full-screen UI or
// flash for any rarity. After the result chat line, clickable chat buttons
// arrive at the bottom of chat: [ 受け取る ] (/gacha accept) and, when a
// reroll is still available, [ 再選 ]/[ 再抽選 ] (/gacha reroll). The reroll
// menu also arrives in chat (/gacha reroll full|item|enchant|level|cancel);
// after a reroll only [ 受け取る ] remains. /gacha resume during a spin must
// still lead to a result + accept.
// Chat is observed via a messagestr log accumulated from join (entries carry
// timestamps, which the legendary timing check needs; ctx.bots.waitMessage
// for the accept button is registered in parallel as a cross-check). The
// decisive judgements are: no windowOpen / currentWindow stays null, result
// chat + accept-button line observed, then /gacha accept consumes the ticket
// and delivers >=1 prize item. Boss-bar titles (抽選中 / ① アイテム確定 /
// ② エンチャント確定 / ③ レベル抽選中… / ③ レベル確定) and a visible
// item_display entity are recorded when Mineflayer can observe them; when it
// cannot, that is a note only (never a FAIL). Large titles, sounds and the
// floating display itself remain for the real-client visual check.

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

function itemAllText(item) {
  if (!item) return "";
  const parts = [];
  try {
    parts.push(strip(JSON.stringify(item)));
  } catch {
    parts.push(String(item.name || ""));
  }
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

// Inventory snapshot signature: slot:name:displayLabel x count per item.
// Used around /gacha accept so a prize delivery is proven by an actual
// inventory change even when the ticket name text is not visible to
// Mineflayer (findTicket fallback), where countTickets alone could
// false-pass with an ineffective accept.
function inventorySignature(b) {
  return b.inventory
    .items()
    .map((item) => {
      let label = "";
      try {
        label = strip(String(item.displayName ?? item.customName ?? ""));
      } catch {
        label = "";
      }
      if (!label) label = strip(String(item.name || ""));
      return `${item.slot}:${item.name}:${label}x${item.count}`;
    })
    .join("|");
}

// Button rows visible in messagestr text: "[ 受け取る ]" plus the reroll
// button. Accept either label variant (再選 / 再抽選) for its presence.
function isAcceptButton(text) {
  return text.includes("受け取る");
}

function hasRerollButton(text) {
  return text.includes("再選") || text.includes("再抽選");
}

// Result chat line variants: "✦ <レア> 開封！ ／ …" normally, but upside
// rolls say "<レア> 上振れ！" and pity rolls "<レア> 天井発動！" (or
// "<レア> 天井発動・上振れ！"), none of which contain 開封. Accept all.
function isResultChat(text) {
  return text.includes("開封") || text.includes("上振れ") || text.includes("天井発動");
}

export async function run(ctx) {
  let bot = null;
  // Chat entries accumulated from join (messagestr drops click events, but
  // the "[ 受け取る ]" button text itself is visible).
  const chatLog = []; // { at, text }
  const windowOpens = []; // { at, title }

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

  function pollBossBars(obs) {
    if (!bot || !obs) return [];
    const titles = bossBarList(bot).map(barTitle).filter(Boolean);
    for (const title of titles) obs.seen.add(title);
    return titles;
  }

  function bossBarDetail(obs) {
    const titles = [...obs.seen];
    return {
      titles,
      sawAny: titles.length > 0 || obs.created.length > 0,
      sawSpinning: titles.some((title) => title.includes("抽選中")),
      sawStageBar: titles.some(
        (title) =>
          title.includes("① アイテム確定") ||
          title.includes("② エンチャント確定") ||
          title.includes("③ レベル抽選中") ||
          title.includes("③ レベル確定") ||
          title.includes("確定")
      ),
    };
  }

  // Residual boss-bar check: note-only. Titles still showing 抽選中/確定
  // after the reveal are reported via ctx.note, never an error.
  async function checkBossBarResidual(obs, label) {
    const deadline = Date.now() + 2_000;
    let left = [];
    while (Date.now() < deadline) {
      left = pollBossBars(obs).filter((title) => title.includes("抽選中") || title.includes("確定"));
      if (left.length === 0) break;
      await ctx.sleep(150);
    }
    pollBossBars(obs);
    const cleared = left.length === 0;
    if (!cleared) {
      ctx.note(`${label} boss bar may still be up after reveal (note only): ${left.join(" | ")}`);
    }
    return cleared;
  }

  function scanItemDisplay() {
    try {
      const entities = bot && bot.entities ? Object.values(bot.entities) : [];
      return entities.some(
        (e) =>
          e &&
          (e.name === "item_display" ||
            e.kind === "item_display" ||
            e.type === "item_display" ||
            e.displayName === "item_display")
      );
    } catch {
      return false;
    }
  }

  function assertNoWindowOpened(label, snapshot) {
    const opened = windowOpens.slice(snapshot);
    if (opened.length > 0) {
      const titles = opened.map((w) => w.title).join(" | ");
      throw new Error(
        `chest window opened during ${label} (B-292 abolishes chest UI); titles=${titles || "(empty)"}`
      );
    }
    if (bot.currentWindow) {
      const title = windowTitle(bot.currentWindow);
      try {
        bot.closeWindow(bot.currentWindow);
      } catch {
        // ignore
      }
      throw new Error(`window still open after ${label} (B-292 abolishes chest UI), title=${title}`);
    }
  }

  // Wait for the result chat line and the 受け取る button line after `fromIndex`.
  // ctx.bots.waitMessage is registered in parallel for the accept button as a
  // cross-check; the messagestr log (with timestamps) is the primary judgement.
  // Boss-bar polling and item_display scanning run alongside (note-only).
  async function waitForReveal({ label, fromIndex, startedAt, timeoutMs, resultIncludes, obs, state }) {
    let wmAccept = null;
    try {
      if (ctx.bots && typeof ctx.bots.waitMessage === "function") {
        wmAccept = ctx.bots
          .waitMessage(bot, (l) => strip(l).includes("受け取る"), timeoutMs)
          .catch(() => null);
      }
    } catch {
      wmAccept = null;
    }
    const deadline = Date.now() + timeoutMs;
    let resultEntry = null;
    let acceptEntry = null;
    while (Date.now() < deadline) {
      if (obs) pollBossBars(obs);
      if (state && !state.sawItemDisplay && scanItemDisplay()) state.sawItemDisplay = true;
      const fresh = chatLog.slice(fromIndex);
      if (!resultEntry) {
        resultEntry =
          fresh.find((e) => isResultChat(e.text) && (!resultIncludes || e.text.includes(resultIncludes))) ||
          null;
      }
      if (!acceptEntry) {
        acceptEntry = fresh.find((e) => isAcceptButton(e.text)) || null;
      }
      if (resultEntry && acceptEntry) break;
      await ctx.sleep(100);
    }
    if (!resultEntry || !acceptEntry) {
      const recent = chatLog
        .slice(fromIndex)
        .slice(-8)
        .map((e) => e.text)
        .join(" | ")
        .slice(0, 600);
      const bars = obs ? [...obs.seen].join(" | ").slice(0, 200) : "";
      throw new Error(
        `${label} result/button not observed within ${timeoutMs}ms ` +
          `(result=${resultEntry ? resultEntry.text.slice(0, 120) : "none"} ` +
          `accept=${acceptEntry ? acceptEntry.text.slice(0, 120) : "none"} recent=[${recent}] bossBars=[${bars}])`
      );
    }
    let wmLine = "";
    if (wmAccept) {
      try {
        const heard = await Promise.race([wmAccept, ctx.sleep(500).then(() => null)]);
        if (heard) wmLine = strip(heard).slice(0, 160);
      } catch {
        wmLine = "";
      }
    }
    return {
      resultEntry,
      acceptEntry,
      resultMs: resultEntry.at - startedAt,
      acceptMs: acceptEntry.at - startedAt,
      wmLine,
    };
  }

  // Reroll menu: a message containing やめる and one containing 全部
  // (normally a single button row with both, plus a cost line).
  async function waitForRerollMenu({ label, fromIndex, timeoutMs, obs, state }) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      if (obs) pollBossBars(obs);
      if (state && !state.sawItemDisplay && scanItemDisplay()) state.sawItemDisplay = true;
      const fresh = chatLog.slice(fromIndex);
      const cancelEntry = fresh.find((e) => e.text.includes("やめる")) || null;
      const allEntry = fresh.find((e) => e.text.includes("全部")) || null;
      if (cancelEntry && allEntry) {
        return { entries: fresh, text: fresh.map((e) => e.text).join(" | ").slice(0, 400) };
      }
      await ctx.sleep(100);
    }
    const recent = chatLog
      .slice(fromIndex)
      .slice(-8)
      .map((e) => e.text)
      .join(" | ")
      .slice(0, 600);
    throw new Error(`${label} reroll menu (やめる/全部) not observed within ${timeoutMs}ms; recent=[${recent}]`);
  }

  // Command version of the old claim check: /gacha accept (no window click),
  // then poll until the ticket is gone and >=1 prize item is held.
  async function acceptAndVerifyPrize(rarityLabel) {
    const itemsBeforeAccept = totalItemCount(bot);
    const papersBeforeAccept = countPapers(bot);
    const signatureBeforeAccept = inventorySignature(bot);
    const winSnapshot = windowOpens.length;
    bot.chat("/gacha accept");
    const deadline = Date.now() + 8_000;
    let tickets = -1;
    let total = 0;
    let papers = papersBeforeAccept;
    let signatureAfterAccept = signatureBeforeAccept;
    while (Date.now() < deadline) {
      tickets = countTickets(bot);
      total = totalItemCount(bot);
      papers = countPapers(bot);
      signatureAfterAccept = inventorySignature(bot);
      if (tickets === 0 && total >= 1 && signatureAfterAccept !== signatureBeforeAccept) break;
      await ctx.sleep(250);
    }
    if (tickets !== 0) {
      throw new Error(`expected ticket consumed after /gacha accept (${rarityLabel}), tickets=${tickets}`);
    }
    if (total < 1) {
      throw new Error(`expected >=1 prize item after /gacha accept (${rarityLabel}), items=${total}`);
    }
    if (signatureAfterAccept === signatureBeforeAccept) {
      throw new Error(
        `inventory unchanged after /gacha accept (${rarityLabel}); accept may have had no effect ` +
          `(sigBefore=[${signatureBeforeAccept.slice(0, 160)}] sigAfter=[${signatureAfterAccept.slice(0, 160)}])`
      );
    }
    assertNoWindowOpened(`${rarityLabel} accept`, winSnapshot);
    // Name-independent cross-check (same as B-290): a prize may itself be
    // paper, so remaining paper is reported and treated as the prize.
    if (papers > 0) {
      ctx.note(
        `${rarityLabel} paper remains after accept (papersBeforeAccept=${papersBeforeAccept} papersAfter=${papers}); treated as prize paper`
      );
    }
    const names = bot.inventory.items().map((item) => item.name).join(",");
    return (
      `ticketsAfter=0 itemsAfter=${total} itemsBeforeAccept=${itemsBeforeAccept} ` +
      `papersBeforeAccept=${papersBeforeAccept} papersAfter=${papers} inventoryChanged=true ` +
      `sigBefore=[${signatureBeforeAccept.slice(0, 120)}] sigAfter=[${signatureAfterAccept.slice(0, 120)}] (${names})`
    );
  }

  async function prepareHeldPull({ rarityKey, rarityLabel }) {
    await clearBot();
    const gave = strip(await ctx.rcon.command(`gacha ticket give ${rarityKey} 1 ${BOT}`));
    const ticket = await findTicket(rarityLabel);
    await holdTicket(ticket);
    const obs = attachBossBarObserver();
    const state = { sawItemDisplay: scanItemDisplay() };
    await bot.look(0, 0.9, true);
    await ctx.sleep(150);
    return { rarityKey, rarityLabel, gave, obs, state };
  }

  function triggerRightClick(pull) {
    pull.fromChatIndex = chatLog.length;
    pull.winSnapshot = windowOpens.length;
    pull.startedAt = Date.now();
    bot.activateItem();
  }

  function bossBarNotes(pull, bd, label) {
    if (!bd.sawAny) {
      ctx.note(
        `${label} boss bar not observable via Mineflayer (no bossBarCreated / bot.bossBars titles); judged by chat result/buttons/accept`
      );
    } else if (!bd.sawSpinning) {
      ctx.note(`${label} boss bar 抽選中 not observed via Mineflayer; judged by chat result/buttons/accept`);
    }
    if (!pull.state.sawItemDisplay) {
      ctx.note(`${label} ItemDisplay (item_display) not observable via Mineflayer entities; note only`);
    }
  }

  async function heldTicketPullAndAccept({ rarityKey, rarityLabel, pollTimeoutMs, resultIncludes, timingAssert }) {
    const pull = await prepareHeldPull({ rarityKey, rarityLabel });
    try {
      triggerRightClick(pull);
      const reveal = await waitForReveal({
        label: rarityKey,
        fromIndex: pull.fromChatIndex,
        startedAt: pull.startedAt,
        timeoutMs: pollTimeoutMs,
        resultIncludes,
        obs: pull.obs,
        state: pull.state,
      });
      assertNoWindowOpened(`${rarityKey} pull`, pull.winSnapshot);
      if (bot.currentWindow !== null) {
        throw new Error(`${rarityKey} currentWindow not null after reveal`);
      }
      if (timingAssert) {
        // Legendary must be the 60-tick timeline (~2.95s): assert
        // 2800..5000ms so the high-rarity 54-tick (~2.65s) timeline is
        // excluded. Measured ms stay in the step detail below.
        const ms = reveal.acceptMs;
        if (!(ms >= 2_800 && ms <= 5_000)) {
          throw new Error(
            `legendary reveal elapsed ${ms}ms out of expected 2800..5000ms (resultMs=${reveal.resultMs}, acceptBtnMs=${ms})`
          );
        }
      }
      const bossCleared = await checkBossBarResidual(pull.obs, rarityKey);
      const bd = bossBarDetail(pull.obs);
      pollBossBars(pull.obs);
      bossBarNotes(pull, bd, rarityKey);
      const verify = await acceptAndVerifyPrize(rarityLabel);
      return (
        `give=${pull.gave.slice(0, 60)} | resultMs=${reveal.resultMs} acceptBtnMs=${reveal.acceptMs} ` +
        `result=[${reveal.resultEntry.text.slice(0, 160)}] acceptBtn=[${reveal.acceptEntry.text.slice(0, 160)}]` +
        `${reveal.wmLine ? ` waitMessageAccept=[${reveal.wmLine}]` : ""}` +
        ` hasRerollButton=${hasRerollButton(reveal.acceptEntry.text)} | noChestWindow=true currentWindow=null` +
        ` | bossbarSpinning=${bd.sawSpinning} stageBar=${bd.sawStageBar} bossbarCleared=${bossCleared}` +
        ` bossTitles=[${bd.titles.join(" | ").slice(0, 200)}] | itemDisplay=${pull.state.sawItemDisplay}` +
        ` | ${verify}`
      );
    } finally {
      pull.obs.detach();
    }
  }

  async function heldTicketRerollAndAccept() {
    const grantOut = strip(await ctx.rcon.command(`fugujobs grant ${BOT} 20000`));
    const pull = await prepareHeldPull({ rarityKey: "common", rarityLabel: "コモン" });
    try {
      triggerRightClick(pull);
      const reveal1 = await waitForReveal({
        label: "common-reroll-first",
        fromIndex: pull.fromChatIndex,
        startedAt: pull.startedAt,
        timeoutMs: 12_000,
        resultIncludes: null,
        obs: pull.obs,
        state: pull.state,
      });
      assertNoWindowOpened("common reroll first pull", pull.winSnapshot);
      if (!hasRerollButton(reveal1.acceptEntry.text)) {
        throw new Error(
          `reroll button missing on first result accept line: ${reveal1.acceptEntry.text.slice(0, 200)}`
        );
      }
      await checkBossBarResidual(pull.obs, "common-reroll-first");

      const menuFrom = chatLog.length;
      const menuWinSnapshot = windowOpens.length;
      bot.chat("/gacha reroll");
      const menu = await waitForRerollMenu({
        label: "reroll menu",
        fromIndex: menuFrom,
        timeoutMs: 10_000,
        obs: pull.obs,
        state: pull.state,
      });
      assertNoWindowOpened("reroll menu", menuWinSnapshot);

      const rerollFrom = chatLog.length;
      const rerollWinSnapshot = windowOpens.length;
      const rerollStartedAt = Date.now();
      bot.chat("/gacha reroll full");
      const reveal2 = await waitForReveal({
        label: "common-rerolled",
        fromIndex: rerollFrom,
        startedAt: rerollStartedAt,
        timeoutMs: 15_000,
        resultIncludes: null,
        obs: pull.obs,
        state: pull.state,
      });
      assertNoWindowOpened("reroll full replay", rerollWinSnapshot);
      if (hasRerollButton(reveal2.acceptEntry.text)) {
        throw new Error(
          `reroll button still present after reroll (accept-only expected): ${reveal2.acceptEntry.text.slice(0, 200)}`
        );
      }
      const bossCleared = await checkBossBarResidual(pull.obs, "common-rerolled");
      const bd = bossBarDetail(pull.obs);
      bossBarNotes(pull, bd, "common-rerolled");
      const verify = await acceptAndVerifyPrize("コモン再抽選");
      return (
        `grant(fugujobs grant ${BOT} 20000)=${grantOut.slice(0, 80)} | give=${pull.gave.slice(0, 60)}` +
        ` | first resultMs=${reveal1.resultMs} acceptBtnMs=${reveal1.acceptMs}` +
        ` acceptBtn=[${reveal1.acceptEntry.text.slice(0, 160)}] hasRerollButton=true` +
        ` | menu=[${menu.text.slice(0, 300)}]` +
        ` | rerolled resultMs=${reveal2.resultMs} acceptBtnMs=${reveal2.acceptMs}` +
        ` result=[${reveal2.resultEntry.text.slice(0, 160)}]` +
        ` acceptBtn=[${reveal2.acceptEntry.text.slice(0, 160)}] hasRerollButton=false` +
        ` | noChestWindow=true currentWindow=null` +
        ` | bossbarSpinning=${bd.sawSpinning} stageBar=${bd.sawStageBar} bossbarCleared=${bossCleared}` +
        ` bossTitles=[${bd.titles.join(" | ").slice(0, 200)}] | itemDisplay=${pull.state.sawItemDisplay}` +
        ` | ${verify}`
      );
    } finally {
      pull.obs.detach();
    }
  }

  async function heldTicketResumeAndAccept() {
    const pull = await prepareHeldPull({ rarityKey: "common", rarityLabel: "コモン" });
    try {
      // Strict resume proof (no note-only fallback): bossBarCreated is
      // observable in past live runs, so a resume that is refused or never
      // restarts the presentation must FAIL here instead of passing on the
      // original spin completing.
      // 1) Right-click, then first wait for the initial presentation's boss
      // bar to be created (max 2s): that proves the spin started and the
      // player-gate pull processing finished, so /gacha resume is not sent
      // into a still-busy gate.
      const createdAtPullStart = pull.obs.created.length;
      triggerRightClick(pull);
      const initialBarDeadline = Date.now() + 2_000;
      let initialBarCreated = false;
      while (Date.now() < initialBarDeadline && !initialBarCreated) {
        pollBossBars(pull.obs);
        if (pull.obs.created.length > createdAtPullStart) {
          initialBarCreated = true;
        } else {
          await ctx.sleep(100);
        }
      }
      if (!initialBarCreated) {
        throw new Error("initial presentation boss bar not created within 2000ms after right-click (spin did not start)");
      }
      pollBossBars(pull.obs);
      const createdBeforeResume = pull.obs.created.length;
      // 2) Record the chat index/time, then send /gacha resume exactly once.
      const resumeChatFrom = chatLog.length;
      const resumeChatAt = Date.now();
      const resumeSentAfterMs = resumeChatAt - pull.startedAt;
      const resumeRefusalWords = [
        "お待ちください",
        "再開できるガチャはありません",
        "再開できません",
        "再開に失敗",
        "中断",
      ];
      const findResumeRefusal = () =>
        chatLog
          .slice(resumeChatFrom)
          .find((e) => resumeRefusalWords.some((w) => e.text.includes(w))) || null;
      bot.chat("/gacha resume");
      // 3) A restarted presentation creates a NEW boss bar. Poll up to 2s for
      // obs.created to increase; no increase = resume had no effect = FAIL.
      let resumeBossBarRestarted = false;
      const resumePollDeadline = Date.now() + 2_000;
      while (Date.now() < resumePollDeadline && !resumeBossBarRestarted) {
        pollBossBars(pull.obs);
        if (pull.obs.created.length > createdBeforeResume) {
          resumeBossBarRestarted = true;
        } else {
          await ctx.sleep(100);
        }
      }
      if (!resumeBossBarRestarted) {
        throw new Error("resume did not restart presentation (no new boss bar created)");
      }
      const resumeCreatedDelta = pull.obs.created.length - createdBeforeResume;
      // 4) Any refusal wording received after the resume command also fails.
      const refusalAfterRestart = findResumeRefusal();
      if (refusalAfterRestart) {
        throw new Error(
          `resume refused after restart observed (resumeChatAt=${resumeChatAt}): ${refusalAfterRestart.text.slice(0, 200)}`
        );
      }
      const reveal = await waitForReveal({
        label: "common-resume",
        fromIndex: pull.fromChatIndex,
        startedAt: pull.startedAt,
        timeoutMs: 15_000,
        resultIncludes: null,
        obs: pull.obs,
        state: pull.state,
      });
      // Refusal wording arriving during the resumed reveal also fails.
      const refusalDuringReveal = findResumeRefusal();
      if (refusalDuringReveal) {
        throw new Error(
          `resume refused during resumed reveal (resumeChatAt=${resumeChatAt}): ${refusalDuringReveal.text.slice(0, 200)}`
        );
      }
      assertNoWindowOpened("common resume", pull.winSnapshot);
      if (bot.currentWindow !== null) {
        throw new Error("common resume currentWindow not null after reveal");
      }
      const bossCleared = await checkBossBarResidual(pull.obs, "common-resume");
      const bd = bossBarDetail(pull.obs);
      bossBarNotes(pull, bd, "common-resume");
      const verify = await acceptAndVerifyPrize("コモン再開");
      return (
        `give=${pull.gave.slice(0, 60)} | resumeSentAfterMs=${resumeSentAfterMs} (one /gacha resume during spin)` +
        ` | resumeBossBarRestarted=true resumeCreatedDelta=${resumeCreatedDelta}` +
        ` resumeRefused=false resumeChatFrom=${resumeChatFrom}` +
        ` bossBarCreatedBeforeResume=${createdBeforeResume} bossBarCreatedAfterResume=${pull.obs.created.length}` +
        ` (resume後にボスバー新規作成を観測し拒否文言なし = 再開の裏付け)` +
        ` | resultMs=${reveal.resultMs} acceptBtnMs=${reveal.acceptMs}` +
        ` result=[${reveal.resultEntry.text.slice(0, 160)}] acceptBtn=[${reveal.acceptEntry.text.slice(0, 160)}]` +
        `${reveal.wmLine ? ` waitMessageAccept=[${reveal.wmLine}]` : ""}` +
        ` | noChestWindow=true currentWindow=null` +
        ` | bossbarSpinning=${bd.sawSpinning} stageBar=${bd.sawStageBar} bossbarCleared=${bossCleared}` +
        ` bossTitles=[${bd.titles.join(" | ").slice(0, 200)}] | itemDisplay=${pull.state.sawItemDisplay}` +
        ` | ${verify}`
      );
    } finally {
      pull.obs.detach();
    }
  }

  try {
    ctx.note(
      "大きな文字3段階開示・浮遊ItemDisplay・音等の演出は Mineflayer では観測しない（結果チャット＋受け取るボタン＋ボスバー観測＋受取で判定・ユーザー実機確認）"
    );
    // Step timeouts below sum to 280s (20+90+40+50+40+40), within budgetMs (300s).

    await ctx.step(
      "FuguGacha稼働確認",
      async () => {
        const line = await ctx.log.waitFor(/FuguGacha enabled/, 20_000);
        return strip(line).slice(0, 160);
      },
      20_000
    );

    await ctx.step(
      "参加＆サバイバル準備",
      async () => {
        bot = await ctx.bots.join(BOT, 90_000);
        bot.physicsEnabled = false;
        // Accumulate chat from the start of the run: result/button/menu
        // lines are searched from a per-action index into this log.
        bot.on("messagestr", (msg) => {
          chatLog.push({ at: Date.now(), text: strip(msg) });
        });
        // B-292 abolishes chest UI: record any windowOpen, close it at once,
        // and let assertNoWindowOpened turn it into an explicit error.
        bot.on("windowOpen", (win) => {
          windowOpens.push({ at: Date.now(), title: windowTitle(win) });
          try {
            bot.closeWindow(win);
          } catch {
            // ignore
          }
        });
        await ctx.rcon.command(`gamemode survival ${BOT}`);
        await clearBot();
        await ctx.sleep(500);
        return `joined ${BOT} survival clear ok`;
      },
      90_000
    );

    await ctx.step(
      "common手持ち開封（チェストUIなし・結果チャット＋受け取る/再選ボタン・/gacha accept・景品確認）",
      async () => {
        return heldTicketPullAndAccept({
          rarityKey: "common",
          rarityLabel: "コモン",
          pollTimeoutMs: 12_000,
          resultIncludes: null,
          timingAssert: false,
        });
      },
      40_000
    );

    await ctx.step(
      "common再抽選（/gacha rerollメニュー・/gacha reroll full・再選ボタンなし・受け取る）",
      async () => {
        return heldTicketRerollAndAccept();
      },
      50_000
    );

    await ctx.step(
      "legendary手持ち開封（レジェンダリー結果・約2.95秒（2800ms以上）・受け取る・景品確認）",
      async () => {
        return heldTicketPullAndAccept({
          rarityKey: "legendary",
          rarityLabel: "レジェンダリー",
          pollTimeoutMs: 15_000,
          resultIncludes: "レジェンダリー",
          timingAssert: true,
        });
      },
      40_000
    );

    await ctx.step(
      "/gacha resume再開（スピン中resume・結果＋受け取る・景品確認）",
      async () => {
        return heldTicketResumeAndAccept();
      },
      40_000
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
