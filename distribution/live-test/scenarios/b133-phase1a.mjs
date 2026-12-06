// B-133 Phase 1A live verification on the desktop verify server.
// One bot (fugubot1), no OP needed, 11s gap between player chat commands,
// idempotent across 2+ consecutive runs, ~6 screenshots.

export const budgetMs = 12 * 60 * 1000;

const BOT = process.env.FUGU_B133_BOT || "fugubot1";
const COMMAND_GAP_MS = 11_000;
const HURT_GAP_MS = 1_300;

const TAG_THORNS = "fugu_b133_thorns";
const TAG_PET = "fugu_b133_pet";
const TAG_DROP = "fugu_b133_drop";
const TAG_BOSS = "fugu_b133_boss";
const ALL_TAGS = [TAG_THORNS, TAG_PET, TAG_DROP, TAG_BOSS];

const PDC_GACHA_PRIZE = "fugu:gacha_prize";
const PDC_CONSUMED_KEYS = "fugu:consumed_enchant_keys";
const PDC_CONSUMED_PROT = "fugu:consumed_protection";
const PDC_PET_PICKUP = "fuguplayerux:pet_upg_pickup";
const PDC_PET_HEALTH = "fuguplayerux:pet_upg_health";

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

function textOf(value) {
  if (value == null) return "";
  if (typeof value === "string") return value;
  try {
    return JSON.stringify(value);
  } catch {
    return String(value);
  }
}

function itemBlob(item) {
  if (!item) return "";
  const parts = [item.name, textOf(item.displayName), textOf(item.customName), textOf(item.nbt)];
  if (item.components) parts.push(textOf(item.components));
  if (Array.isArray(item.lore)) parts.push(item.lore.map(textOf).join(" "));
  if (Array.isArray(item.customLore)) parts.push(item.customLore.map(textOf).join(" "));
  return strip(parts.join(" "));
}

function windowTitle(window) {
  if (!window || window.title == null) return "";
  const title = window.title;
  if (typeof title === "string") return strip(title);
  const parts = [];
  try {
    if (typeof title.toString === "function") {
      const text = title.toString();
      if (text && text !== "[object Object]") parts.push(strip(text));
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

function minorOf(text) {
  const match = strip(text).match(/([0-9]+)(?:\.([0-9]+))?/);
  if (!match) throw new Error(`no amount in: ${text}`);
  const whole = Number(match[1]);
  const frac = `${match[2] || ""}00`.slice(0, 2);
  return whole * 100 + Number(frac);
}

function lastNumber(text) {
  const nums = String(text).match(/-?\d+(?:\.\d+)?/g);
  return nums ? Number(nums[nums.length - 1]) : null;
}

function missingNbt(text) {
  return /found nothing|No entity was found|does not have|doesn't have|doesn.t have|Unable to find|No such element|no elements matching/i.test(
    String(text)
  );
}

function difficultyName(text) {
  const match = String(text).match(/\b(peaceful|easy|normal|hard)\b/i);
  return match ? match[1].toLowerCase() : null;
}

function passed(text) {
  return /passed|成功/i.test(String(text)) && !/failed|失敗/i.test(String(text));
}

function fmt(pos) {
  return `${Number(pos.x).toFixed(2)} ${Number(pos.y).toFixed(2)} ${Number(pos.z).toFixed(2)}`;
}

function countItem(bot, name) {
  return bot.inventory
    .items()
    .filter((item) => item && item.name === name)
    .reduce((sum, item) => sum + item.count, 0);
}

function normalizeUuid(value) {
  const hex = String(value || "").replace(/-/g, "").toLowerCase();
  if (!/^[0-9a-f]{32}$/.test(hex)) return "";
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

function uuidToInts(uuid) {
  const hex = normalizeUuid(uuid).replace(/-/g, "");
  if (!hex) throw new Error(`bad uuid: ${uuid}`);
  const out = [];
  for (let i = 0; i < 4; i += 1) {
    const n = Number.parseInt(hex.slice(i * 8, i * 8 + 8), 16);
    out.push(n >= 0x80000000 ? n - 0x100000000 : n);
  }
  return out;
}

export async function run(ctx) {
  let bot = null;
  let lastCmd = 0;
  const hurtAt = new Map();
  const state = {
    platform: null,
    difficulty: null,
    difficultyChanged: false,
    stand: null,
  };

  async function rcon(cmd) {
    return strip(await ctx.rcon.command(cmd));
  }

  async function cleanupEntities() {
    for (const tag of ALL_TAGS) {
      await rcon(`kill @e[tag=${tag}]`);
    }
  }

  async function pause() {
    const wait = lastCmd + COMMAND_GAP_MS - Date.now();
    if (wait > 0) await ctx.sleep(wait);
    lastCmd = Date.now();
  }

  async function command(text, pred, timeout = 20_000) {
    await pause();
    const heard = pred
      ? ctx.bots.waitMessage(bot, (line) => pred(strip(line)), timeout)
      : null;
    bot.chat(text);
    return heard ? strip(await heard) : "";
  }

  function waitWindow(timeoutMs = 15_000) {
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        bot.removeListener("windowOpen", onOpen);
        reject(new Error("window timeout"));
      }, timeoutMs);
      function onOpen(win) {
        clearTimeout(timer);
        bot.removeListener("windowOpen", onOpen);
        resolve(win);
      }
      bot.once("windowOpen", onOpen);
    });
  }

  async function closeWindow() {
    const win = bot && bot.currentWindow;
    if (!win) return;
    try {
      bot.closeWindow(win);
    } catch (err) {
      ctx.note(`closeWindow: ${err.message}`);
    }
    const deadline = Date.now() + 3_000;
    while (bot.currentWindow && Date.now() < deadline) {
      await ctx.sleep(100);
    }
    await ctx.sleep(200);
  }

  async function openWindowAfter(chatText, expectedTitle, timeoutMs = 15_000) {
    await closeWindow();
    const pending = waitWindow(timeoutMs);
    await pause();
    bot.chat(chatText);
    const win = await pending;
    await ctx.sleep(300);
    const title = windowTitle(win);
    if (expectedTitle && !title.includes(expectedTitle)) {
      throw new Error(`unexpected window title for ${chatText}: ${title}`);
    }
    return win;
  }

  async function balanceMinor() {
    const line = await command("/fugu balance", (text) => text.includes("の残高="), 15_000);
    const match = line.match(/残高=([0-9]+(?:\.[0-9]+)?)/);
    if (!match) throw new Error(`balance missing: ${line}`);
    return minorOf(match[1]);
  }

  async function tp(pos) {
    await rcon(`tp ${BOT} ${fmt(pos)}`);
    await ctx.sleep(400);
  }

  async function clearGearAndInv() {
    await rcon(`item replace entity ${BOT} armor.head with minecraft:air`);
    await rcon(`item replace entity ${BOT} armor.chest with minecraft:air`);
    await rcon(`item replace entity ${BOT} armor.legs with minecraft:air`);
    await rcon(`item replace entity ${BOT} armor.feet with minecraft:air`);
    await rcon(`item replace entity ${BOT} weapon.offhand with minecraft:air`);
    await rcon(`clear ${BOT}`);
    const deadline = Date.now() + 8_000;
    while (Date.now() < deadline) {
      if (bot.inventory.items().length === 0) {
        await ctx.sleep(150);
        return;
      }
      await ctx.sleep(150);
    }
    throw new Error(`${BOT} inventory not cleared`);
  }

  async function give(itemId, count = 1) {
    const name = itemId.replace("minecraft:", "");
    const before = countItem(bot, name);
    const reply = await rcon(`give ${BOT} ${itemId} ${count}`);
    const deadline = Date.now() + 8_000;
    while (Date.now() < deadline) {
      if (countItem(bot, name) >= before + count) return reply;
      await ctx.sleep(150);
    }
    throw new Error(`give ${itemId} timed out: ${reply}`);
  }

  async function enchantGiveSlot(enchantCmd, targetSlot) {
    await rcon(`item replace entity ${BOT} container.0 with minecraft:air`);
    const heard = ctx.bots.waitMessage(
      bot,
      (line) => line.includes("運営付与:"),
      8_000
    ).catch(() => "");
    const reply = await rcon(enchantCmd);
    if (/不明|禁止|エラー|unknown|incorrect/i.test(reply)) {
      throw new Error(`${enchantCmd} failed: ${reply}`);
    }
    await heard;
    await ctx.sleep(200);
    if (targetSlot) {
      const moved = await rcon(
        `item replace entity ${BOT} ${targetSlot} from entity ${BOT} container.0`
      );
      if (/error|unknown|incorrect|failed/i.test(moved)) {
        throw new Error(`equip ${targetSlot} failed: ${moved}`);
      }
      await rcon(`item replace entity ${BOT} container.0 with minecraft:air`);
      await ctx.sleep(150);
    }
    return reply;
  }

  async function readHealth(selector) {
    const raw = await rcon(`data get entity ${selector} Health`);
    if (missingNbt(raw)) return null;
    const value = lastNumber(raw);
    if (value == null || Number.isNaN(value)) {
      throw new Error(`health not numeric for ${selector}: ${raw}`);
    }
    return value;
  }

  async function healBotFull() {
    await rcon(`effect clear ${BOT}`);
    await rcon(`effect give ${BOT} minecraft:instant_health 1 10 true`);
    await ctx.sleep(350);
    await rcon(`effect clear ${BOT}`);
    await rcon(`effect give ${BOT} minecraft:saturation 1 5 true`);
    await ctx.sleep(250);
    await rcon(`effect clear ${BOT}`);
    const hp = await readHealth(BOT);
    if (hp == null || hp < 19.0) {
      throw new Error(`${BOT} failed to heal to full: hp=${hp}`);
    }
    return hp;
  }

  async function waitHurtGap(selector) {
    const waitMs = (hurtAt.get(selector) || 0) + HURT_GAP_MS - Date.now();
    if (waitMs > 0) await ctx.sleep(waitMs);
  }

  async function pdcGet(selector, key) {
    const raw = await rcon(`data get entity ${selector} BukkitValues."${key}"`);
    if (!missingNbt(raw)) return { present: true, raw };
    const all = await rcon(`data get entity ${selector} BukkitValues`);
    if (!missingNbt(all) && all.includes(key)) return { present: true, raw: all };
    return { present: false, raw };
  }

  async function readMaxHealth(selector) {
    for (const attr of ["minecraft:max_health", "minecraft:generic.max_health"]) {
      const reply = await rcon(`attribute ${selector} ${attr} get`);
      const num = lastNumber(reply);
      if (num != null && !/unknown|no such|not found|incorrect|error/i.test(reply)) {
        return num;
      }
    }
    throw new Error(`cannot read max_health for ${selector}`);
  }

  async function consumeHeld(itemName) {
    const invSlot = bot.inventory.items().find((it) => it && it.name === itemName);
    if (!invSlot) throw new Error(`${itemName} not in inventory`);
    if (invSlot.slot >= 36 && invSlot.slot <= 44) {
      bot.setQuickBarSlot(invSlot.slot - 36);
    } else {
      await bot.clickWindow(invSlot.slot, 0, 0);
      await ctx.sleep(150);
      await bot.clickWindow(36, 0, 0);
      await ctx.sleep(150);
      bot.setQuickBarSlot(0);
    }
    await ctx.sleep(250);
    try {
      await bot.consume();
    } catch (err) {
      // Some Mineflayer versions refuse consuming food when food === 20; lower food slightly and retry.
      ctx.note(`consume ${itemName} initial retry (${err.message})`);
      await rcon(`effect give ${BOT} minecraft:hunger 3 127 true`);
      const deadline = Date.now() + 4_000;
      while (bot.food >= 20 && Date.now() < deadline) {
        await ctx.sleep(200);
      }
      await rcon(`effect clear ${BOT}`);
      await ctx.sleep(200);
      await bot.consume();
    }
    await ctx.sleep(400);
  }

  async function placePlatform() {
    const spots = [
      [25200, 220, 25200],
      [25200, 180, 25200],
      [25200, 140, 25200],
      [20200, 200, 20200],
    ];
    for (const [x, y, z] of spots) {
      await rcon(`tp ${BOT} ${x} ${y} ${z}`);
      await ctx.sleep(400);
      const checks = await Promise.all([
        rcon(`execute at ${BOT} if block ~ ~-1 ~ minecraft:air`),
        rcon(`execute at ${BOT} if block ~ ~ ~ minecraft:air`),
        rcon(`execute at ${BOT} if block ~ ~1 ~ minecraft:air`),
        rcon(`execute at ${BOT} if block ~ ~2 ~ minecraft:air`),
      ]);
      if (checks.every((line) => passed(line))) {
        state.platform = { x1: x - 6, y: y - 1, z1: z - 6, x2: x + 6, z2: z + 6 };
        state.stand = { x: x + 0.5, y, z: z + 0.5 };
        await rcon(
          `fill ${state.platform.x1} ${state.platform.y} ${state.platform.z1} ${state.platform.x2} ${state.platform.y} ${state.platform.z2} minecraft:stone`
        );
        await tp(state.stand);
        return fmt(state.stand);
      }
    }
    throw new Error("no clear sky spot for b133 platform");
  }

  async function removePlatform() {
    if (!state.platform) return;
    const p = state.platform;
    await rcon(`fill ${p.x1} ${p.y} ${p.z1} ${p.x2} ${p.y} ${p.z2} minecraft:air`);
    state.platform = null;
  }

  async function claimGachaReelIfOpen() {
    const deadline = Date.now() + 12_000;
    while (Date.now() < deadline) {
      const win = bot.currentWindow;
      if (win && windowTitle(win).includes("ガチャ")) {
        const claimSlot = win.slots && win.slots[22];
        if (claimSlot && claimSlot.name === "lime_concrete") {
          try {
            await bot.clickWindow(22, 0, 0);
          } catch {
            await closeWindow();
          }
          await ctx.sleep(600);
          // Handle 3% free-spin chain if another reel opened
          if (!bot.currentWindow) break;
        }
      } else if (bot.inventory.items().length > 0) {
        break;
      }
      await ctx.sleep(200);
    }
    await closeWindow();
  }

  try {
    await ctx.step(
      "join, arena setup, and funds",
      async () => {
        await cleanupEntities();
        state.difficulty = difficultyName(await rcon("difficulty"));
        if (state.difficulty === "peaceful") {
          await rcon("difficulty easy");
          state.difficultyChanged = true;
        }
        bot = await ctx.bots.join(BOT, 90_000);
        bot.physicsEnabled = false;
        await rcon(`gamemode survival ${BOT}`);
        await clearGearAndInv();
        await rcon(`effect clear ${BOT}`);
        const spot = await placePlatform();
        bot.physicsEnabled = true;

        // Clean up any leftover consumed enchants from an aborted earlier run
        const consumedBefore = await pdcGet(BOT, PDC_CONSUMED_KEYS);
        if (consumedBefore.present) {
          await give("minecraft:milk_bucket", 1);
          await consumeHeld("milk_bucket");
          await clearGearAndInv();
        }

        let bal = await balanceMinor();
        if (bal < 500_000) {
          await rcon(`fugujobs grant ${BOT} 3000`);
          await ctx.sleep(400);
          bal = await balanceMinor();
          if (bal < 500_000) {
            await rcon(`fugujobs grant ${BOT} 3000`);
            await ctx.sleep(400);
            bal = await balanceMinor();
          }
        }
        if (bal < 250_000) {
          throw new Error(`insufficient balance for b133 suite: ${bal}`);
        }
        return `spot=${spot} bal=${bal} diff=${state.difficulty}`;
      },
      180_000
    );

    // ==========================================================================
    // Step 1: Gacha creative block & Gacha prize -> ServerShop sell refusal
    // ==========================================================================
    await ctx.step(
      "step1 gacha creative gate and shop arbitrage block",
      async () => {
        const balBeforeCreative = await balanceMinor();
        await rcon(`gamemode creative ${BOT}`);
        await ctx.sleep(250);
        const creativeMsg = await command(
          "/gacha pull",
          (line) => line.includes("サバイバル") || line.includes("利用できます")
        );
        if (!creativeMsg.includes("サバイバル／アドベンチャーモードでのみ利用できます")) {
          throw new Error(`unexpected creative gacha message: ${creativeMsg}`);
        }
        const balAfterCreative = await balanceMinor();
        if (balAfterCreative !== balBeforeCreative) {
          throw new Error(`creative gacha changed balance: ${balBeforeCreative} -> ${balAfterCreative}`);
        }

        await rcon(`gamemode survival ${BOT}`);
        await clearGearAndInv();
        await ctx.sleep(250);

        const pullFuture = ctx.bots.waitMessage(
          bot,
          (line) => line.includes("ガチャ抽選中") || line.includes("未完了のガチャ") || line.includes("ガチャ失敗"),
          15_000
        );
        await pause();
        bot.chat("/gacha pull");
        const pullReply = strip(await pullFuture);
        if (pullReply.includes("ガチャ失敗")) {
          throw new Error(`gacha pull failed: ${pullReply}`);
        }
        if (pullReply.includes("未完了のガチャ")) {
          await command("/gacha resume", null);
        }
        await claimGachaReelIfOpen();

        const prizeWaitEnd = Date.now() + 8_000;
        while (bot.inventory.items().length === 0 && Date.now() < prizeWaitEnd) {
          await ctx.sleep(200);
        }
        const items = bot.inventory.items();
        if (items.length === 0) {
          throw new Error("no gacha prize delivered into inventory");
        }
        const pbvNbt = await rcon(
          `data get entity ${BOT} Inventory[0].components."minecraft:custom_data".PublicBukkitValues`
        );
        if (!pbvNbt.includes(PDC_GACHA_PRIZE)) {
          throw new Error(`gacha prize missing ${PDC_GACHA_PRIZE}: ${pbvNbt.slice(0, 260)}`);
        }

        // Hold the gacha prize in main hand and check /shop sell refusal
        const prize = items[0];
        if (prize.slot >= 36 && prize.slot <= 44) {
          bot.setQuickBarSlot(prize.slot - 36);
        } else {
          await bot.clickWindow(prize.slot, 0, 0);
          await ctx.sleep(150);
          await bot.clickWindow(36, 0, 0);
          await ctx.sleep(150);
          bot.setQuickBarSlot(0);
        }
        await ctx.sleep(250);
        const balAfterPull = await balanceMinor();

        // /shop sell opens Mode.SELL GUI where clicking the player's item slot runs ShopGachaRules before Oracle checks
        const shopWin = await openWindowAfter("/shop sell", "サーバーショップ", 20_000);
        const invStart = Number.isFinite(shopWin.inventoryStart) ? shopWin.inventoryStart : 54;
        let targetSlot = -1;
        for (let i = invStart; i < shopWin.slots.length; i += 1) {
          const s = shopWin.slots[i];
          if (s && s.name === prize.name) {
            targetSlot = i;
            break;
          }
        }
        if (targetSlot < 0) {
          throw new Error(`prize ${prize.name} not visible in /shop sell inventory`);
        }
        const refusedFuture = ctx.bots.waitMessage(
          bot,
          (line) => line.includes("ガチャ景品はサーバーショップで買い取れません"),
          10_000
        );
        await bot.clickWindow(targetSlot, 0, 0);
        const refusedMsg = strip(await refusedFuture);
        await ctx.sleep(300);
        await ctx.shot(bot, "b133-01-gacha-shop-block");
        await closeWindow();

        const balAfterSellAttempt = await balanceMinor();
        if (balAfterSellAttempt !== balAfterPull) {
          throw new Error(`shop sell altered balance: ${balAfterPull} -> ${balAfterSellAttempt}`);
        }
        await clearGearAndInv();
        return `prize=${prize.name} refused=${refusedMsg} bal=${balAfterSellAttempt}`;
      },
      180_000
    );

    // ==========================================================================
    // Step 2: EnchantBridge protection (40 vs 2048), thorns (2047 vs 2048), milk
    // ==========================================================================
    await ctx.step(
      "step2 enchant protection thorns and milk cleanse",
      async () => {
        await clearGearAndInv();
        await tp(state.stand);
        await healBotFull();

        // Protection Lv40: must NOT be invincible
        await enchantGiveSlot(
          `fuguenchant give diamond_chestplate protection 40 ${BOT}`,
          "armor.chest"
        );
        await waitHurtGap(BOT);
        const h40Before = await healBotFull();
        await rcon(`damage ${BOT} 10 minecraft:mob_attack`);
        hurtAt.set(BOT, Date.now());
        await ctx.sleep(350);
        const h40After = await readHealth(BOT);
        if (h40After == null || h40Before - h40After <= 0.2) {
          throw new Error(`protection 40 took unexpected 0 damage: ${h40Before} -> ${h40After}`);
        }

        // Protection Lv2048: 0 damage invincibility
        await clearGearAndInv();
        await enchantGiveSlot(
          `fuguenchant give diamond_chestplate protection 2048 ${BOT}`,
          "armor.chest"
        );
        await waitHurtGap(BOT);
        const h2048Before = await healBotFull();
        await rcon(`damage ${BOT} 10 minecraft:mob_attack`);
        hurtAt.set(BOT, Date.now());
        await ctx.sleep(450);
        const h2048After = await readHealth(BOT);
        if (h2048After == null || Math.abs(h2048Before - h2048After) > 0.05) {
          throw new Error(`protection 2048 took damage: ${h2048Before} -> ${h2048After}`);
        }

        // Thorns GEAR_SUM total 2047 across 5 pieces (4x409 + 411 = 2047, 100% proc, sub-cap non-lethal)
        await clearGearAndInv();
        await healBotFull();
        const thornsArmor = [
          ["diamond_helmet", "armor.head", 409],
          ["diamond_chestplate", "armor.chest", 409],
          ["diamond_leggings", "armor.legs", 409],
          ["diamond_boots", "armor.feet", 409],
        ];
        for (const [mat, slot, lv] of thornsArmor) {
          await enchantGiveSlot(`fuguenchant give ${mat} thorns ${lv} ${BOT}`, slot);
        }
        await enchantGiveSlot(`fuguenchant give stick thorns 411 ${BOT}`, "weapon.offhand");

        const zombiePos = { x: state.stand.x + 2.0, y: state.stand.y, z: state.stand.z };
        await rcon(
          `summon minecraft:zombie ${fmt(zombiePos)} {Tags:["${TAG_THORNS}"],NoAI:1b,PersistenceRequired:1b,Health:20f}`
        );
        await rcon(`effect give @e[tag=${TAG_THORNS},limit=1] minecraft:fire_resistance 300 0 true`);
        await rcon(`data merge entity @e[tag=${TAG_THORNS},limit=1] {Health:20f,Fire:0s}`);
        await waitHurtGap(BOT);
        await rcon(`damage ${BOT} 10 minecraft:mob_attack by @e[tag=${TAG_THORNS},limit=1]`);
        hurtAt.set(BOT, Date.now());
        await ctx.sleep(450);
        const zAfter2047 = await readHealth(`@e[tag=${TAG_THORNS},limit=1]`);
        if (zAfter2047 == null || zAfter2047 < 0.9 || zAfter2047 >= 19.99) {
          throw new Error(`thorns total 2047 expected non-lethal reflect (0.9..19.99 HP), got: ${zAfter2047}`);
        }

        // Thorns GEAR_SUM total 2048 across 5 pieces (4x409 + 412 = 2048) -> guaranteed instant kill
        await healBotFull();
        await rcon(`item replace entity ${BOT} weapon.offhand with minecraft:air`);
        await enchantGiveSlot(`fuguenchant give stick thorns 412 ${BOT}`, "weapon.offhand");
        await rcon(`data merge entity @e[tag=${TAG_THORNS},limit=1] {Health:20f,Fire:0s}`);
        await waitHurtGap(BOT);
        await rcon(`damage ${BOT} 10 minecraft:mob_attack by @e[tag=${TAG_THORNS},limit=1]`);
        hurtAt.set(BOT, Date.now());
        await ctx.sleep(500);
        const zAfter2048 = await readHealth(`@e[tag=${TAG_THORNS},limit=1]`);
        if (zAfter2048 != null && zAfter2048 > 0) {
          throw new Error(`thorns 2048 failed instant kill: zombie HP=${zAfter2048}`);
        }
        await rcon(`kill @e[tag=${TAG_THORNS}]`);

        // Consumed enchant food + milk cleanse
        await clearGearAndInv();
        await healBotFull();
        const grantReply = await enchantGiveSlot(
          `fuguenchant give golden_apple protection 100 ${BOT}`,
          null
        );
        await consumeHeld("golden_apple");

        const pdcWaitEnd = Date.now() + 4_000;
        let storedProt = { present: false, raw: "" };
        while (Date.now() < pdcWaitEnd) {
          storedProt = await pdcGet(BOT, PDC_CONSUMED_PROT);
          if (storedProt.present) break;
          await ctx.sleep(200);
        }
        if (!storedProt.present || !/100/.test(storedProt.raw)) {
          throw new Error(`consumed protection not stored after eating: ${storedProt.raw}`);
        }

        await clearGearAndInv();
        await give("minecraft:milk_bucket", 1);
        const cleanseFuture = ctx.bots.waitMessage(
          bot,
          (line) => line.includes("牛乳を飲んで") && line.includes("エンチャント効果を解除しました"),
          10_000
        );
        await consumeHeld("milk_bucket");
        const cleanseMsg = strip(await cleanseFuture);
        await ctx.sleep(250);
        const afterMilk = await pdcGet(BOT, PDC_CONSUMED_KEYS);
        if (afterMilk.present) {
          throw new Error(`consumed_enchant_keys remained after milk: ${afterMilk.raw}`);
        }
        await ctx.shot(bot, "b133-02-enchant-milk-clear");
        await clearGearAndInv();
        return `prot40=${h40Before}->${h40After} prot2048=${h2048Before}->${h2048After} thorns2047HP=${zAfter2047} grant=${grantReply.slice(0, 40)} milk=${cleanseMsg}`;
      },
      180_000
    );

    // ==========================================================================
    // Step 3: DeathKeep permanent upgrade GUI (/deathkeep upgrade)
    // ==========================================================================
    await ctx.step(
      "step3 deathkeep permanent upgrade GUI",
      async () => {
        const dkWin = await openWindowAfter("/deathkeep upgrade", "デスキープ強化", 20_000);
        if (!dkWin.slots || dkWin.slots.length < 27) {
          throw new Error(`unexpected deathkeep upgrade size: ${dkWin.slots ? dkWin.slots.length : 0}`);
        }
        await ctx.shot(bot, "b133-03-deathkeep-upgrade-gui");

        // Prefer slot 15 (FREE_SLOTS), fallback to 11 (DISCOUNT) or 13 (TTL) if maxed on repeat runs
        let targetSlot = 15;
        for (const candidate of [15, 11, 13]) {
          const blob = itemBlob(dkWin.slots[candidate]);
          targetSlot = candidate;
          if (!blob.includes("最大レベル到達")) break;
        }
        const beforeBlob = itemBlob(dkWin.slots[targetSlot]);
        const beforeMatch = beforeBlob.match(/Lv\.(\d+)\s*\/\s*(\d+)/);
        const beforeLv = beforeMatch ? Number(beforeMatch[1]) : 0;
        const maxLv = beforeMatch ? Number(beforeMatch[2]) : 10;

        const msgFuture = ctx.bots.waitMessage(
          bot,
          (line) =>
            line.includes("デスキープ強化")
            || line.includes("すでに最大レベルです")
            || line.includes("前回の強化完了記録を整理しました"),
          15_000
        );
        await bot.clickWindow(targetSlot, 0, 0);
        const msg = strip(await msgFuture);

        if (beforeLv < maxLv) {
          if (!msg.includes(`Lv.${beforeLv + 1}`) && !msg.includes("整理しました")) {
            throw new Error(`unexpected deathkeep upgrade reply: ${msg}`);
          }
          const deadline = Date.now() + 4_000;
          while (Date.now() < deadline) {
            const live = bot.currentWindow || dkWin;
            const updated = itemBlob(live.slots && live.slots[targetSlot]);
            if (updated.includes(`Lv.${beforeLv + 1}`)) break;
            await ctx.sleep(150);
          }
        }
        await closeWindow();
        return `slot=${targetSlot} beforeLv=${beforeLv} msg=${msg}`;
      },
      60_000
    );

    // ==========================================================================
    // Step 4: Pet permanent upgrade GUI (/pet upgrade) + auto pickup
    // ==========================================================================
    await ctx.step(
      "step4 pet permanent upgrade GUI and auto pickup",
      async () => {
        await cleanupEntities();
        await clearGearAndInv();
        await tp(state.stand);

        const uuidRaw = await rcon(`data get entity ${BOT} UUID`);
        const uuidMatch = String(uuidRaw).match(/\[I;\s*(-?\d+)\s*,\s*(-?\d+)\s*,\s*(-?\d+)\s*,\s*(-?\d+)\s*\]/);
        let ints = "";
        if (uuidMatch) {
          ints = uuidMatch.slice(1, 5).join(",");
        } else {
          const ownerUuid = normalizeUuid(bot.uuid);
          if (!ownerUuid) throw new Error(`missing bot uuid: bot.uuid=${bot.uuid} raw=${uuidRaw}`);
          ints = uuidToInts(ownerUuid).join(",");
        }

        const wolfAt = { x: state.stand.x - 3.0, y: state.stand.y, z: state.stand.z };
        const playerObserveAt = { x: state.stand.x + 2.5, y: state.stand.y, z: state.stand.z }; // 5.5m from wolf
        const dropAt = { x: wolfAt.x + 1.0, y: wolfAt.y, z: wolfAt.z }; // 1m from wolf, 4.5m from player

        const summonReply = await rcon(
          `summon minecraft:wolf ${fmt(wolfAt)} {Tags:["${TAG_PET}"],PersistenceRequired:1b,Tame:1b,Sitting:1b,Owner:[I;${ints}],CustomName:{text:"B133Wolf"},CustomNameVisible:0b}`
        );
        if (/error|unknown|incorrect|failed/i.test(summonReply)) {
          throw new Error(`summon wolf failed: ${summonReply}`);
        }
        await ctx.sleep(300);

        // Stand close to wolf (< 12m) and open /pet upgrade
        const petWin = await openWindowAfter("/pet upgrade", "ペット強化", 20_000);
        if (!petWin.slots || petWin.slots.length < 27) {
          throw new Error(`unexpected pet upgrade size: ${petWin.slots ? petWin.slots.length : 0}`);
        }
        await ctx.shot(bot, "b133-04-pet-upgrade-gui");

        // Slot 16: PICKUP -> Lv.1 + PDC fuguplayerux:pet_upg_pickup
        const pickupMsgFuture = ctx.bots.waitMessage(
          bot,
          (line) => line.includes("アイテム拾得") && line.includes("Lv.1"),
          15_000
        );
        await bot.clickWindow(16, 0, 0);
        const pickupMsg = strip(await pickupMsgFuture);

        const pdcDeadline = Date.now() + 4_000;
        let pickupPdc = { present: false, raw: "" };
        while (Date.now() < pdcDeadline) {
          pickupPdc = await pdcGet(`@e[tag=${TAG_PET},limit=1]`, PDC_PET_PICKUP);
          if (pickupPdc.present) break;
          await ctx.sleep(150);
        }
        if (!pickupPdc.present) {
          throw new Error(`pet missing ${PDC_PET_PICKUP} PDC: ${pickupPdc.raw}`);
        }

        // Slot 11: HEALTH -> Lv.1 + MAX_HEALTH increases
        const maxHpBefore = await readMaxHealth(`@e[tag=${TAG_PET},limit=1]`);
        const hpMsgFuture = ctx.bots.waitMessage(
          bot,
          (line) => line.includes("最大体力強化") && line.includes("Lv.1"),
          15_000
        );
        await bot.clickWindow(11, 0, 0);
        const hpMsg = strip(await hpMsgFuture);
        await ctx.sleep(300);
        const healthPdc = await pdcGet(`@e[tag=${TAG_PET},limit=1]`, PDC_PET_HEALTH);
        const maxHpAfter = await readMaxHealth(`@e[tag=${TAG_PET},limit=1]`);
        if (!healthPdc.present || !(maxHpAfter > maxHpBefore)) {
          throw new Error(
            `pet health upgrade check failed: pdc=${healthPdc.present} hp ${maxHpBefore} -> ${maxHpAfter}`
          );
        }
        await closeWindow();

        // Move 5.5m away (outside player vanilla pickup range, inside 48m owner range) & test auto-pickup
        await tp(playerObserveAt);
        await clearGearAndInv();
        await rcon(
          `summon minecraft:item ${fmt(dropAt)} {Tags:["${TAG_DROP}"],PickupDelay:0s,Item:{id:"minecraft:stick",count:1}}`
        );

        const pickupDeadline = Date.now() + 6_000;
        let gotStick = false;
        let dropGone = false;
        while (Date.now() < pickupDeadline) {
          gotStick = countItem(bot, "stick") >= 1;
          const dropCheck = await rcon(`data get entity @e[tag=${TAG_DROP},limit=1] UUID`);
          dropGone = missingNbt(dropCheck);
          if (gotStick && dropGone) break;
          await ctx.sleep(250);
        }
        if (!gotStick || !dropGone) {
          throw new Error(`pet auto pickup incomplete: gotStick=${gotStick} dropGone=${dropGone}`);
        }

        try {
          if (bot.entity && bot.entity.position) {
            const pos = bot.entity.position;
            await bot.lookAt(
              pos.offset(wolfAt.x - pos.x, 0.5, wolfAt.z - pos.z),
              true
            );
          }
        } catch {
          // optional aim for screenshot
        }
        await ctx.sleep(200);
        await ctx.shot(bot, "b133-05-pet-pickup-ok");
        await cleanupEntities();
        await clearGearAndInv();
        return `${pickupMsg} | ${hpMsg} | maxHp=${maxHpBefore}->${maxHpAfter} | picked=stick`;
      },
      90_000
    );

    // ==========================================================================
    // Step 5: RPG /hunt GUI + MobBridge HealthNametag boss protection smoke
    // ==========================================================================
    await ctx.step(
      "step5 hunt GUI and HealthNametag external boss protection",
      async () => {
        await cleanupEntities();
        await tp(state.stand);

        const huntWin = await openWindowAfter("/hunt", "協力ハント", 20_000);
        if (!huntWin.slots || huntWin.slots.length < 27) {
          throw new Error(`unexpected hunt GUI size: ${huntWin.slots ? huntWin.slots.length : 0}`);
        }
        await ctx.shot(bot, "b133-06-hunt-gui");
        await closeWindow();

        // Summon zombie carrying HealthNametag external boss scoreboard tag (fugu_hunt_boss)
        const bossAt = { x: state.stand.x + 2.5, y: state.stand.y, z: state.stand.z };
        const summonBoss = await rcon(
          `summon minecraft:zombie ${fmt(bossAt)} {Tags:["${TAG_BOSS}","fugu_hunt_boss"],NoAI:1b,PersistenceRequired:1b,Health:40f,CustomName:{text:"B133Boss"},CustomNameVisible:1b}`
        );
        if (/error|unknown|incorrect|failed/i.test(summonBoss)) {
          throw new Error(`summon boss failed: ${summonBoss}`);
        }
        await rcon(`effect give @e[tag=${TAG_BOSS},limit=1] minecraft:fire_resistance 300 0 true`);
        await rcon(`data merge entity @e[tag=${TAG_BOSS},limit=1] {Fire:0s}`);
        await ctx.sleep(300);
        const nameBefore = await rcon(`data get entity @e[tag=${TAG_BOSS},limit=1] CustomName`);
        if (!nameBefore.includes("B133Boss")) {
          throw new Error(`boss CustomName missing before hit: ${nameBefore}`);
        }

        await rcon(`damage @e[tag=${TAG_BOSS},limit=1] 1 minecraft:player_attack`);
        await ctx.sleep(2_000);
        const nameAfter = await rcon(`data get entity @e[tag=${TAG_BOSS},limit=1] CustomName`);
        if (!nameAfter.includes("B133Boss") || nameAfter.includes("❤")) {
          throw new Error(`HealthNametag overwrote protected boss name: ${nameAfter}`);
        }
        await rcon(`kill @e[tag=${TAG_BOSS}]`);
        return `huntSlots=${huntWin.slots.length} bossName=${nameAfter.slice(0, 120)}`;
      },
      60_000
    );
  } finally {
    try {
      await closeWindow();
    } catch {
      // ignore
    }
    try {
      await cleanupEntities();
    } catch {
      // ignore
    }
    try {
      if (state.platform) await removePlatform();
    } catch {
      // ignore
    }
    try {
      if (state.difficultyChanged && state.difficulty) {
        await rcon(`difficulty ${state.difficulty}`);
      }
    } catch {
      // ignore
    }
    try {
      await rcon(`gamemode survival ${BOT}`);
      await rcon(`effect clear ${BOT}`);
      await rcon(`clear ${BOT}`);
    } catch {
      // ignore
    }
    await ctx.bots.disconnect();
  }
}
