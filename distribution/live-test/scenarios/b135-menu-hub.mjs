// B-135 Lane 1 live verification on the desktop verify server (26.2).
// Bot: fugubot1 only. 11s gap between player chat commands, idempotent across 2+ runs.
// Covers the vanilla 9-category chest: unread mailbox CMD 11002 -> tab switch -> claim ->
// read CMD 11001 -> another category -> /menu chest -> raid-world fail-closed, with 6 screenshots
// via ctx.shot.

import fs from "node:fs";

export const budgetMs = 8 * 60 * 1000;

const BOT = "fugubot1";
const COMMAND_GAP_MS = 11_000;
const CMD_EMPTY = 11001;
const CMD_PENDING = 11002;

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

function clip(text, max = 220) {
  const flat = String(text ?? "").replace(/\s+/g, " ").trim();
  return flat.length <= max ? flat : `${flat.slice(0, max)}…`;
}

function windowTitle(window) {
  if (!window || window.title == null) return "";
  const title = window.title;
  if (typeof title === "string") return strip(title);
  const parts = [];
  try {
    if (typeof title.toString === "function") {
      const plain = title.toString();
      if (plain && plain !== "[object Object]") parts.push(strip(plain));
    }
  } catch {
    // ignore
  }
  try {
    parts.push(strip(JSON.stringify(title.json ?? title)));
  } catch {
    parts.push(strip(String(title)));
  }
  return parts.join(" ");
}

function componentData(item, type) {
  const components = item && item.components;
  if (!Array.isArray(components)) return null;
  for (const component of components) {
    const name = String(component && (component.type ?? component.id) ? (component.type ?? component.id) : "")
      .replace(/^minecraft:/, "");
    if (name === type) return component.data ?? component.value ?? component;
  }
  return null;
}

function customModelData(item) {
  const data = componentData(item, "custom_model_data");
  if (data) {
    const floats = data.floats ?? (data.value && data.value.floats) ?? data;
    if (Array.isArray(floats) && floats.length > 0) {
      return Math.round(Number(floats[0]));
    }
  }
  const legacy = item && item.nbt && item.nbt.value && item.nbt.value.CustomModelData;
  if (legacy && typeof legacy.value === "number") return Math.round(legacy.value);
  return null;
}

function slotName(item) {
  return item && item.name ? String(item.name) : "";
}

function describeSlot(item) {
  if (!item) return "(empty)";
  return `${slotName(item) || "?"} cmd=${customModelData(item) ?? "-"}`;
}

export async function run(ctx) {
  let bot = null;
  let testError = null;
  let returnPos = null;
  const lastCmd = new Map();

  async function rcon(cmd) {
    return strip(await ctx.rcon.command(cmd));
  }

  async function pauseUntil(name) {
    const target = (lastCmd.get(name) || 0) + COMMAND_GAP_MS;
    const wait = target - Date.now();
    if (wait > 0) await ctx.sleep(wait);
    lastCmd.set(name, Date.now());
  }

  async function playerCommand(cmd, pred, timeoutMs = 20_000) {
    await pauseUntil(bot.username);
    const seen = [];
    const onMsg = (line) => seen.push(strip(line));
    bot.on("messagestr", onMsg);
    const heard = pred ? ctx.bots.waitMessage(bot, (line) => pred(strip(line)), timeoutMs) : null;
    if (heard) heard.catch(() => {});
    bot.chat(cmd);
    try {
      return heard ? strip(await heard) : "";
    } catch (err) {
      throw new Error(`${bot.username} ${cmd}: ${err.message}; saw=${seen.join(" | ") || "(none)"}`);
    } finally {
      bot.removeListener("messagestr", onMsg);
    }
  }

  async function capture(name) {
    const file = await ctx.shot(bot, name);
    if (process.env.FUGU_NO_SHOTS === "1") {
      return `${name} (shots disabled)`;
    }
    if (!file) throw new Error(`screenshot ${name} was not written`);
    const stat = fs.statSync(file);
    if (!stat.isFile() || stat.size <= 0) {
      throw new Error(`screenshot ${name} is empty (${stat.size} bytes)`);
    }
    return `${name} (${stat.size} bytes)`;
  }

  function waitWindow(timeoutMs = 15_000) {
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        bot.removeListener("windowOpen", onOpen);
        reject(new Error("windowOpen timeout"));
      }, timeoutMs);
      function onOpen(win) {
        clearTimeout(timer);
        resolve(win);
      }
      bot.once("windowOpen", onOpen);
    });
  }

  async function closeGui() {
    if (!bot || !bot.currentWindow) return;
    try {
      bot.closeWindow(bot.currentWindow);
    } catch {
      // already closed
    }
    const deadline = Date.now() + 2_500;
    while (bot.currentWindow && Date.now() < deadline) {
      await ctx.sleep(50);
    }
    await ctx.sleep(150);
  }

  async function openMenuCommand(cmd) {
    await closeGui();
    await pauseUntil(bot.username);
    const pending = waitWindow(15_000);
    bot.chat(cmd);
    const win = await pending;
    await ctx.sleep(450);
    const title = windowTitle(win);
    if (!title.includes("ふぐメニュー")) {
      throw new Error(`unexpected /menu window title: ${title || "(empty)"}`);
    }
    return win;
  }

  function currentSlot(slot) {
    const win = bot && bot.currentWindow;
    return win && win.slots ? win.slots[slot] : null;
  }

  async function waitSlot(slot, predicate, timeoutMs, label) {
    const deadline = Date.now() + timeoutMs;
    let last = null;
    while (Date.now() < deadline) {
      const item = currentSlot(slot);
      if (item) {
        last = item;
        if (predicate(item, slot)) return item;
      }
      await ctx.sleep(150);
    }
    throw new Error(`${label}: slot ${slot} did not match; last=${describeSlot(last)}`);
  }

  function findSlot(predicate, from = 18, to = 44) {
    const win = bot && bot.currentWindow;
    if (!win || !win.slots) return -1;
    for (let slot = from; slot <= to; slot++) {
      const item = win.slots[slot];
      if (item && predicate(item, slot)) return slot;
    }
    return -1;
  }

  async function waitFor(predicate, timeoutMs, label) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      const value = predicate();
      if (value) return value;
      await ctx.sleep(150);
    }
    throw new Error(`${label}: condition not met`);
  }

  async function click(slot, label) {
    if (!bot || !bot.currentWindow) throw new Error(`${label}: no open window`);
    try {
      await bot.clickWindow(slot, 0, 0);
    } catch (err) {
      throw new Error(`${label}: click slot ${slot} failed: ${err.message}`);
    }
    await ctx.sleep(500);
  }

  async function clickCollect(slot, predicate, timeoutMs, label) {
    if (!bot || !bot.currentWindow) throw new Error(`${label}: no open window`);
    const lines = [];
    const onMsg = (line) => {
      const clean = strip(line).trim();
      if (clean) lines.push(clean);
    };
    bot.on("messagestr", onMsg);
    try {
      await bot.clickWindow(slot, 0, 0);
      const deadline = Date.now() + timeoutMs;
      while (Date.now() < deadline) {
        if (predicate(lines)) {
          await ctx.sleep(300);
          return lines;
        }
        await ctx.sleep(100);
      }
      throw new Error(`${label}: expected chat missing; saw=${lines.join(" | ") || "(none)"}`);
    } finally {
      bot.removeListener("messagestr", onMsg);
    }
  }

  async function returnToOverworld() {
    if (!returnPos) return;
    const { x, y, z } = returnPos;
    await rcon(`execute in minecraft:overworld run tp ${BOT} ${x.toFixed(2)} ${y.toFixed(2)} ${z.toFixed(2)}`);
    returnPos = null;
    await ctx.sleep(1_000);
  }

  async function cleanup() {
    const problems = [];
    if (bot) {
      try {
        await closeGui();
      } catch {
        // ignore
      }
    }
    try {
      await returnToOverworld();
    } catch (err) {
      problems.push(`return ${BOT} to overworld: ${err.message}`);
    }
    try {
      await rcon(`deop ${BOT}`);
      await rcon(`gamemode survival ${BOT}`);
      await rcon(`effect clear ${BOT}`);
      await rcon(`clear ${BOT}`);
    } catch (err) {
      problems.push(`reset ${BOT}: ${err.message}`);
    }
    await ctx.bots.disconnect();
    if (problems.length) {
      ctx.note(`cleanup warnings: ${problems.join("; ")}`);
    }
  }

  try {
    // =========================================================================
    // Setup: join fugubot1 as non-OP with a clean inventory
    // =========================================================================
    await ctx.step(
      "join fugubot1 and grant one unread mailbox item",
      async () => {
        await rcon(`deop ${BOT}`);
        bot = await ctx.bots.join(BOT, 90_000);
        await rcon(`gamemode survival ${BOT}`);
        await rcon(`effect clear ${BOT}`);
        await rcon(`clear ${BOT}`);
        await ctx.sleep(400);

        // FuguCore /fugu reward is Player + OP only: grant -> immediately deop.
        const rewardKey = `b135-mail-${Date.now()}-${Math.floor(Math.random() * 10000)}`;
        await rcon(`op ${BOT}`);
        await ctx.sleep(250);
        let rewardMsg = "";
        try {
          rewardMsg = await playerCommand(
            `/fugu reward ${rewardKey}`,
            (line) => line.includes("reward ok") || line.includes("reward failed"),
            20_000
          );
        } finally {
          await rcon(`deop ${BOT}`);
        }
        if (!rewardMsg.includes("reward ok")) {
          throw new Error(`/fugu reward failed: ${rewardMsg}`);
        }
        return `reward=${rewardKey}; ${clip(rewardMsg, 120)}`;
      },
      120_000
    );

    // =========================================================================
    // Step 1: /menu opens the chest with an unread (CMD 11002) mailbox badge
    // =========================================================================
    await ctx.step(
      "step1 /menu home shows unread mailbox CMD 11002",
      async () => {
        await openMenuCommand("/menu");
        const item = await waitSlot(
          47,
          (slotItem) => customModelData(slotItem) === CMD_PENDING,
          15_000,
          "home unread mailbox"
        );
        const homeMailSlot = await waitSlot(
          22,
          (slotItem) => customModelData(slotItem) === CMD_PENDING,
          10_000,
          "home center unread mailbox"
        );
        const homeSlot = currentSlot(45);
        if (!homeSlot || slotName(homeSlot) !== "nether_star") {
          throw new Error(`home status slot 45 is ${describeSlot(homeSlot)}`);
        }
        const balanceSlot = currentSlot(46);
        if (!balanceSlot || slotName(balanceSlot) !== "gold_ingot") {
          throw new Error(`balance status slot 46 is ${describeSlot(balanceSlot)}`);
        }
        const daySlot = currentSlot(48);
        if (!daySlot || slotName(daySlot) !== "clock") {
          throw new Error(`day status slot 48 is ${describeSlot(daySlot)}`);
        }
        const closeSlot = currentSlot(53);
        if (!closeSlot || slotName(closeSlot) !== "barrier") {
          throw new Error(`close status slot 53 is ${describeSlot(closeSlot)}`);
        }
        const shot = await capture("b135-01-home-unread");
        return `slot47=${describeSlot(item)}; slot22=${describeSlot(homeMailSlot)}; ${shot}`;
      },
      90_000
    );

    // =========================================================================
    // Step 2: rewards tab (slot 0) keeps the same unread badge and shows both mailbox rows
    // =========================================================================
    await ctx.step(
      "step2 rewards tab retains unread mailbox state",
      async () => {
        await click(0, "rewards tab");
        await waitSlot(
          9,
          (item) => slotName(item) === "lime_stained_glass_pane",
          12_000,
          "rewards tab active indicator"
        );
        await waitFor(
          () => findSlot((item) => customModelData(item) === CMD_PENDING) >= 0,
          12_000,
          "rewards claim button"
        );
        const claimSlot = findSlot((item) => customModelData(item) === CMD_PENDING);
        const listIndex = findSlot(
          (item, slot) => slot !== claimSlot && customModelData(item) === CMD_PENDING
        );
        if (claimSlot < 0 || listIndex < 0) {
          throw new Error(
            `rewards tab needs two unread mailbox rows; claim=${claimSlot} list=${listIndex}`
          );
        }
        const shot = await capture("b135-02-rewards-tab");
        return `claimSlot=${claimSlot}; listSlot=${listIndex}; ${shot}`;
      },
      60_000
    );

    // =========================================================================
    // Step 3: fixed-bar claim -> mailbox flips to CMD 11001
    // =========================================================================
    await ctx.step(
      "step3 claim mailbox and verify CMD 11001",
      async () => {
        const lines = await clickCollect(
          47,
          (rows) => rows.some((line) => line.includes("件受け取りました")),
          25_000,
          "claim click"
        );
        // Let the post-claim async mailbox refresh settle past its 5s TTL so CMD 11001 is a real
        // read state, not the temporary "確認中" render.
        await ctx.sleep(6_000);
        await waitSlot(
          47,
          (item) => customModelData(item) === CMD_EMPTY,
          15_000,
          "read mailbox fixed bar"
        );
        await waitFor(
          () => findSlot((item) => customModelData(item) === CMD_PENDING) < 0,
          15_000,
          "read mailbox rewards tab"
        );
        const readClaimSlot = findSlot((item) => customModelData(item) === CMD_EMPTY);
        const readListSlot = findSlot(
          (item, slot) => slot !== readClaimSlot && customModelData(item) === CMD_EMPTY
        );
        if (readClaimSlot < 0 || readListSlot < 0) {
          throw new Error(
            `rewards tab needs two read mailbox rows (CMD 11001); claim=${readClaimSlot} list=${readListSlot}`
          );
        }
        const shot = await capture("b135-03-mailbox-claimed");
        await rcon(`clear ${BOT}`);
        return `claimed="${clip(lines.join(" | "), 120)}"; readSlots=${readClaimSlot},${readListSlot}; ${shot}`;
      },
      90_000
    );

    // =========================================================================
    // Step 4: another category (economy, slot 2) and a real command via click (/bukka)
    // =========================================================================
    await ctx.step(
      "step4 economy tab and bukka command execution",
      async () => {
        await click(2, "economy tab");
        await waitSlot(
          11,
          (item) => slotName(item) === "lime_stained_glass_pane",
          12_000,
          "economy tab active indicator"
        );
        await waitFor(
          () => findSlot((item) => slotName(item) === "gold_ingot") >= 0,
          12_000,
          "economy balance row"
        );
        const bukkaSlot = findSlot((item) => slotName(item) === "bread");
        if (bukkaSlot < 0) {
          throw new Error("economy tab has no bread (/bukka) row");
        }
        const lines = await clickCollect(
          bukkaSlot,
          (rows) => rows.some((line) => line.includes("物価かご")),
          20_000,
          "bukka click"
        );
        const shot = await capture("b135-04-economy-bukka");
        return `bukkaSlot=${bukkaSlot}; "${clip(lines.join(" | "), 120)}"; ${shot}`;
      },
      90_000
    );

    // =========================================================================
    // Step 5: /menu chest and direct /menu economy open the vanilla fallback cleanly
    // =========================================================================
    await ctx.step(
      "step5 /menu chest and /menu economy open the vanilla fallback",
      async () => {
        await openMenuCommand("/menu chest");
        const homeSlot = currentSlot(45);
        if (!homeSlot || slotName(homeSlot) !== "nether_star") {
          throw new Error(`/menu chest status slot 45 is ${describeSlot(homeSlot)}`);
        }
        const tabSlot = currentSlot(0);
        if (!tabSlot || slotName(tabSlot) !== "sunflower") {
          throw new Error(`/menu chest rewards tab slot 0 is ${describeSlot(tabSlot)}`);
        }
        const closeSlot = currentSlot(53);
        if (!closeSlot || slotName(closeSlot) !== "barrier") {
          throw new Error(`/menu chest slot 53 is ${describeSlot(closeSlot)}`);
        }
        const claimSlot = currentSlot(47);
        const claimCmd = customModelData(claimSlot);
        if (claimCmd !== CMD_EMPTY && claimCmd !== CMD_PENDING) {
          throw new Error(`/menu chest mailbox slot 47 is ${describeSlot(claimSlot)}`);
        }
        const shot = await capture("b135-05-menu-chest");

        await openMenuCommand("/menu economy");
        await waitSlot(
          11,
          (item) => slotName(item) === "lime_stained_glass_pane",
          12_000,
          "/menu economy active indicator"
        );
        const directBukkaSlot = findSlot((item) => slotName(item) === "bread");
        if (directBukkaSlot < 0) {
          throw new Error("/menu economy did not open economy tab (missing bread /bukka)");
        }
        return `home=${slotName(homeSlot)}; tab=${slotName(tabSlot)}; mailbox=${claimCmd}; economyBukka=${directBukkaSlot}; ${shot}`;
      },
      90_000
    );

    // =========================================================================
    // Step 6: inside the raid world /menu fails closed (deny chat, no window)
    // =========================================================================
    await ctx.step(
      "step6 /menu fails closed in the raid world",
      async () => {
        await closeGui();
        const pos = bot.entity.position;
        returnPos = { x: pos.x, y: pos.y, z: pos.z };
        try {
          await rcon(`effect give ${BOT} minecraft:resistance 60 4 true`);
          await rcon(`effect give ${BOT} minecraft:slow_falling 60 0 true`);
          // FuguRaid creates fugu_raid lazily via RaidWorldService.ensureWorld().
          // Temporarily OP fugubot1 to run /raid test (non-run state so RaidSessionGuard
          // does not intercept /menu first), wait until inside fugu_raid, then deop.
          await rcon(`op ${BOT}`);
          await ctx.sleep(250);
          let raidTestOut = "";
          let dim = "";
          try {
            raidTestOut = await playerCommand(
              "/raid test",
              (line) =>
                line.includes("レイドへ移動しました") ||
                line.includes("レイドを生成中です") ||
                line.includes("移動に失敗") ||
                line.includes("使用できません"),
              20_000
            );
            const deadline = Date.now() + 60_000;
            while (Date.now() < deadline) {
              dim = await rcon(`data get entity ${BOT} Dimension`);
              if (dim.includes("fugu_raid")) break;
              await ctx.sleep(1_000);
            }
          } finally {
            await rcon(`deop ${BOT}`);
          }
          if (!dim.includes("fugu_raid")) {
            throw new Error(
              `${BOT} not in fugu_raid (raidTest="${clip(raidTestOut, 80)}"; dim="${clip(dim, 80)}")`
            );
          }
          await ctx.sleep(300);

          let opened = null;
          const onOpen = (win) => {
            opened = win;
          };
          bot.on("windowOpen", onOpen);
          let denied = "";
          try {
            denied = await playerCommand(
              "/menu",
              (line) => line.includes("レイド中は /menu を開けません"),
              15_000
            );
            await ctx.sleep(2_000);
          } finally {
            bot.removeListener("windowOpen", onOpen);
          }
          if (opened || bot.currentWindow) {
            throw new Error(`raid world /menu opened a window: ${windowTitle(opened || bot.currentWindow)}`);
          }
          const shot = await capture("b135-06-raid-denied");
          return `dim=fugu_raid; denied="${clip(denied, 80)}"; noWindow=true; ${shot}`;
        } finally {
          try {
            await rcon(`deop ${BOT}`);
          } catch {
            // ignore
          }
          await returnToOverworld();
        }
      },
      150_000
    );
  } catch (err) {
    testError = err;
  } finally {
    try {
      await cleanup();
    } catch (cleanupErr) {
      if (!testError) testError = cleanupErr;
      else ctx.note(`cleanup error after failure: ${cleanupErr.message}`);
    }
  }
  if (testError) throw testError;
}
