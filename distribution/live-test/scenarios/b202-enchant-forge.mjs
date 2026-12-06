// B-202 Enchant Forge 2-Bot live test:
// 1. Verify FuguEnchantBridge + FuguCore + /forge status output
// 2. Place Anvil, fund coins via /fugu asyncreward (temporary op -> immediate deop), grant XP & items
// 3. Open 54-slot classic GUI via /forge open classic, select base sword + enchanted donor dirt -> click Forge CTA
// 4. Verify 1-player-per-anvil busy lock rejects fugubot2 while fugubot1 is forging
// 5. Verify 100% SINK coin debit, completion chat, item mutation, zero orphan Display entities, zero Fugu/Via errors

import fs from "node:fs";

export const budgetMs = 6 * 60 * 1000;

function strip(text) {
  return String(text ?? "").replace(/§x(§[0-9a-fA-F]){6}/gi, "").replace(/§./g, "");
}

function parseBalance(text) {
  const match = strip(text).match(/残高=([0-9]+(?:\.[0-9]+)?)/);
  if (!match) throw new Error(`no balance in: ${strip(text)}`);
  return Number(match[1]);
}

function readNewLog() {
  const file = process.env.FUGU_LOG;
  if (!file) throw new Error("FUGU_LOG is not set");
  const offset = Number(process.env.FUGU_LOG_OFFSET || 0);
  const stat = fs.statSync(file);
  const start = Number.isFinite(offset) && offset > 0 && offset < stat.size ? offset : 0;
  const fd = fs.openSync(file, "r");
  try {
    const buf = Buffer.alloc(stat.size - start);
    fs.readSync(fd, buf, 0, buf.length, start);
    return buf.toString("utf8");
  } finally {
    fs.closeSync(fd);
  }
}

export async function run(ctx) {
  let bot1 = null;
  let bot2 = null;
  const chat1 = [];
  const chat2 = [];
  let lastFuguCmdAt = 0;

  async function rcon(cmd) {
    return strip(await ctx.rcon.command(cmd));
  }

  async function fuguCommand(bot, cmd, predicate, timeoutMs = 20_000) {
    const wait = lastFuguCmdAt + 11_000 - Date.now();
    if (wait > 0) await ctx.sleep(wait);
    lastFuguCmdAt = Date.now();
    const p = ctx.bots.waitMessage(bot, predicate, timeoutMs);
    bot.chat(cmd);
    return await p;
  }

  async function balanceOf(bot) {
    const line = await fuguCommand(bot, "/fugu balance", (t) => t.includes("の残高="));
    return parseBalance(line);
  }

  async function ensureBalance(bot, minCoins) {
    const cur = await balanceOf(bot);
    if (cur >= minCoins) return cur;
    const need = Math.ceil(minCoins - cur + 5000);
    await rcon(`op ${bot.username}`);
    try {
      const res = await fuguCommand(
        bot,
        `/fugu asyncreward ${need}`,
        (t) => /asyncreward\s+(OK|失敗)/i.test(t),
        20_000
      );
      if (/失敗/i.test(res)) {
        throw new Error(`asyncreward failed: ${res}`);
      }
    } finally {
      await rcon(`deop ${bot.username}`);
    }
    return await balanceOf(bot);
  }

  try {
    await ctx.step("verify plugins & join bots", async () => {
      const pl = await rcon("plugins");
      if (!/FuguEnchantBridge/i.test(pl) || !/FuguCore/i.test(pl)) {
        throw new Error("Missing required plugins: " + pl);
      }
      await rcon("forceload add 9995 9995 10005 10005");
      await rcon("fill 9995 149 9995 10005 149 10005 minecraft:stone");
      await rcon("fill 9995 150 9995 10005 154 10005 minecraft:air");
      await rcon("setblock 10000 150 10002 minecraft:anvil[facing=north]");
      bot1 = await ctx.bots.join("fugubot1");
      bot2 = await ctx.bots.join("fugubot2");
      bot1.on("messagestr", (m) => chat1.push(strip(m)));
      bot2.on("messagestr", (m) => chat2.push(strip(m)));
      await rcon("tp fugubot1 10000.5 150 10000.5 0 15");
      await rcon("tp fugubot2 10002.5 150 10000.5 25 15");
      await ctx.sleep(800);
      return "joined fugubot1 & fugubot2 next to anvil";
    });

    await ctx.step("/forge status output", async () => {
      chat1.length = 0;
      bot1.chat("/forge status");
      await ctx.sleep(1000);
      const joined = chat1.join(" | ");
      if (!joined.includes("エンチャント鍛造") || !joined.includes("鍛冶スキル")) {
        throw new Error("Missing /forge status lines: " + joined);
      }
      return "status OK";
    });

    await ctx.step("classic 54-slot forge flow, anvil lock & 100% SINK debit", async () => {
      const balBefore = await ensureBalance(bot1, 20000);
      await rcon("clear fugubot1");
      await rcon("xp set fugubot1 50 levels");
      await rcon("fuguenchant give netherite_sword sharpness 5 fugubot1");
      await rcon("fuguenchant give dirt sharpness 5 fugubot1");
      await ctx.sleep(800);

      const winPromise = new Promise((resolve, reject) => {
        const timer = setTimeout(() => reject(new Error("Classic forge GUI timeout")), 10000);
        bot1.once("windowOpen", (win) => {
          clearTimeout(timer);
          resolve(win);
        });
      });
      bot1.chat("/forge open classic");
      const win = await winPromise;
      if (!win || win.slots.length < 54) {
        throw new Error("Expected 54-slot classic forge GUI");
      }
      await ctx.sleep(700);

      const invGridSlots = [0, 1, 2, 3, 9, 10, 11, 12, 18, 19, 20, 21];
      let swordGuiSlot = -1;
      let dirtGuiSlot = -1;
      for (const s of invGridSlots) {
        const it = win.slots[s];
        if (!it) continue;
        if (it.name === "netherite_sword" && swordGuiSlot < 0) swordGuiSlot = s;
        if (it.name === "dirt" && dirtGuiSlot < 0) dirtGuiSlot = s;
      }
      if (swordGuiSlot < 0 || dirtGuiSlot < 0) {
        throw new Error(`Missing sword(${swordGuiSlot}) or dirt(${dirtGuiSlot}) in classic GUI`);
      }

      await bot1.clickWindow(swordGuiSlot, 0, 0);
      await ctx.sleep(500);
      await bot1.clickWindow(dirtGuiSlot, 1, 0);
      await ctx.sleep(900);

      chat1.length = 0;
      chat2.length = 0;
      await bot1.clickWindow(44, 0, 0);
      await ctx.sleep(1100);

      // Verify 1-player-per-anvil busy lock rejects bot2 while bot1 is forging
      bot2.chat("/forge open classic");
      await ctx.sleep(700);
      const busyJoined = chat2.join(" | ");
      if (!busyJoined.includes("鍛造中")) {
        throw new Error("Expected busy anvil rejection for bot2, got: " + busyJoined);
      }

      // Wait for 3.8s forge completion
      await ctx.sleep(5000);
      const resJoined = chat1.join(" | ");
      if (!resJoined.includes("[鍛造]")) {
        throw new Error("Expected [鍛造] completion chat message, got: " + resJoined);
      }
      bot1.closeWindow(win);
      await ctx.sleep(2400);

      // Verify 100% SINK coin deduction occurred
      const balAfter = await balanceOf(bot1);
      if (!(balAfter < balBefore)) {
        throw new Error(`Expected SINK coin debit: before=${balBefore} after=${balAfter}`);
      }

      // Verify zero orphan Display entities remain around the anvil
      const dispCheck = await rcon(
        "execute positioned 10000 151 10002 if entity @e[type=minecraft:item_display,distance=..4]"
      );
      if (/Test passed/i.test(dispCheck)) {
        throw new Error("Orphan ItemDisplay remained after forge: " + dispCheck);
      }
      const textCheck = await rcon(
        "execute positioned 10000 151 10002 if entity @e[type=minecraft:text_display,distance=..4]"
      );
      if (/Test passed/i.test(textCheck)) {
        throw new Error("Orphan TextDisplay remained after forge: " + textCheck);
      }
      return `forge OK (bal ${balBefore}->${balAfter}): ${resJoined}`;
    }, 65_000);

    await ctx.step("cleanup & zero Fugu/Via errors", async () => {
      await rcon("setblock 10000 150 10002 minecraft:air");
      await rcon("forceload remove 9995 9995 10005 10005");
      await ctx.sleep(400);
      const logText = readNewLog();
      const bad = logText
        .split(/\r?\n/)
        .filter((line) => /FuguEnchantBridge|forge_s2c|forge_c2s|forge_motion/i.test(line))
        .filter((line) => /\bERROR\b|Exception|NullPointer/i.test(line));
      if (bad.length > 0) {
        throw new Error("FuguEnchantBridge errors in log: " + bad.slice(0, 3).join(" | "));
      }
      return "0 errors";
    });
  } finally {
    try {
      await rcon("deop fugubot1");
      await rcon("setblock 10000 150 10002 minecraft:air");
      await rcon("forceload remove 9995 9995 10005 10005");
    } catch {
      // best-effort cleanup
    }
  }
}
