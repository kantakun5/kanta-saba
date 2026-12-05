// B-150 (Wave 1 2048LV エンチャント基盤緊急止血) 2-Bot 実機ライブ検証シナリオ
// 1. 起動＆対象7プラグイン確認
// 2. FuguEnchantBridge: Lv2048アイテム付与＋Overworld岩盤破壊拒否
// 2b. 金床>255継承と砥石PDC剥離
// 3. FuguAuction: Lv2048装備の /auction sell ＋ /auction info 真レベル確認 ＋ /auction cancel
// 4. FuguSignShop: 高リスク Lv2048 品の2クリック確認＋購入成立＋無印メタすり替え拒否
// 5. 最終ログ検証 (fuguOrViaCount === 0)

export const budgetMs = 8 * 60 * 1000;

export const configSwaps = [
  { target: "plugins/FuguAuction/config.yml", overlay: "overlays/auction-short.yml" },
];

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const COMMAND_GAP_MS = 11_000;

const EXPECTED_PLUGINS = [
  "FuguEnchantBridge",
  "FuguMobBridge",
  "FuguCrafting",
  "FuguPlayerUx",
  "FuguMinionBridge",
  "FuguAuction",
  "FuguSignShop",
];

const SHOP_SPOTS = [
  [34000, 200, 34000],
  [34000, 160, 34000],
  [35000, 200, 35000],
];

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

function parseBalance(text) {
  const match = strip(text).match(/残高=([0-9]+(?:\.[0-9]+)?)/);
  if (!match) throw new Error(`no balance in: ${strip(text)}`);
  return Number(match[1]);
}

function passed(text) {
  return /passed|成功/i.test(strip(text));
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

export async function run(ctx) {
  const lastCmd = new Map();
  const chats = new Map();
  let bot1 = null;
  let bot2 = null;
  let forceload = null;
  let platform = null;
  let bedrockPos = null;
  let stationPos = null;
  let chest = null;
  let sign = null;
  let shopReady = false;
  let placeSeq = 1;

  async function rcon(cmd) {
    return strip(await ctx.rcon.command(cmd));
  }

  function attachChat(bot) {
    const lines = [];
    const onMsg = (msg) => lines.push(strip(msg));
    bot.on("messagestr", onMsg);
    chats.set(bot.username, {
      lines,
      stop() {
        bot.removeListener("messagestr", onMsg);
      },
    });
  }

  function chatLines(bot) {
    return chats.get(bot.username)?.lines || [];
  }

  async function pause(bot) {
    const at = (lastCmd.get(bot.username) || 0) + COMMAND_GAP_MS;
    const wait = at - Date.now();
    if (wait > 0) await ctx.sleep(wait);
    lastCmd.set(bot.username, Date.now());
  }

  async function command(bot, text, pred, timeout = 20_000) {
    await pause(bot);
    const heard = pred ? ctx.bots.waitMessage(bot, (line) => pred(strip(line)), timeout) : null;
    bot.chat(text);
    return heard ? strip(await heard) : "";
  }

  async function collectCommand(bot, text, waitMs = 3_000) {
    const mark = chatLines(bot).length;
    await pause(bot);
    bot.chat(text);
    await ctx.sleep(waitMs);
    return chatLines(bot).slice(mark);
  }

  async function until(label, pred, timeoutMs) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      const val = await pred();
      if (val) return val;
      await ctx.sleep(200);
    }
    throw new Error(`${label} timed out`);
  }

  async function clearBot(bot) {
    await rcon(`clear ${bot.username}`);
    await until(
      `${bot.username} clear`,
      () => bot.inventory.items().length === 0,
      10_000
    );
  }

  async function waitCount(bot, name, min, timeout = 10_000) {
    return until(
      `${bot.username} ${name}>=${min}`,
      () => {
        const n = countItem(bot, name);
        return n >= min ? n : 0;
      },
      timeout
    );
  }

  async function equip(bot, name) {
    await waitCount(bot, name, 1);
    const item = bot.inventory.items().find((stack) => stack && stack.name === name);
    if (!item) throw new Error(`${bot.username} missing ${name} to equip`);
    await bot.equip(item, "hand");
    await ctx.sleep(400);
  }

  async function findServerSlot(bot, name) {
    const id = `minecraft:${name}`;
    for (let i = 0; i <= 8; i += 1) {
      if (passed(await rcon(`execute if items entity ${bot.username} hotbar.${i} ${id}`))) {
        return { kind: "hotbar", index: i };
      }
    }
    for (let i = 0; i <= 26; i += 1) {
      if (passed(await rcon(`execute if items entity ${bot.username} inventory.${i} ${id}`))) {
        return { kind: "inventory", index: i };
      }
    }
    return null;
  }

  async function selectServerItem(bot, name) {
    const id = `minecraft:${name}`;
    const where = await until(
      `${bot.username} server slot ${name}`,
      () => findServerSlot(bot, name),
      6_000
    );
    let hotbarSlot = where.kind === "hotbar" ? where.index : 0;
    if (where.kind === "inventory") {
      await rcon(
        `item replace entity ${bot.username} hotbar.0 from entity ${bot.username} inventory.${where.index}`
      );
      await rcon(
        `item replace entity ${bot.username} inventory.${where.index} with minecraft:air`
      );
    }
    bot.setQuickBarSlot(hotbarSlot);
    const selectedId = await until(
      `${bot.username} SelectedItem ${id}`,
      async () => {
        const reply = await rcon(`data get entity ${bot.username} SelectedItem.id`);
        return reply.includes(id) ? reply : "";
      },
      4_000
    );
    return { where, hotbarSlot, selectedId };
  }

  async function balanceOf(bot) {
    const line = await command(bot, "/fugu balance", (t) => t.includes("の残高="));
    return parseBalance(line);
  }

  async function ensureBalance(bot, minCoins) {
    const current = await balanceOf(bot);
    if (current >= minCoins) return current;
    const needed = Math.ceil(minCoins - current + 50);
    await rcon(`op ${bot.username}`);
    try {
      const ok = await command(
        bot,
        `/fugu asyncreward ${needed}`,
        (t) => t.includes("asyncreward OK") || t.includes("asyncreward 失敗"),
        20_000
      );
      if (!ok.includes("asyncreward OK")) {
        throw new Error(`asyncreward failed for ${bot.username}: ${ok}`);
      }
    } finally {
      await rcon(`deop ${bot.username}`);
    }
    return await balanceOf(bot);
  }

  async function waitPos(bot, x, y, z) {
    await until(
      `${bot.username} tp ${x} ${y} ${z}`,
      () => {
        const pos = bot.entity && bot.entity.position;
        return pos && Math.abs(pos.x - x) < 3 && Math.abs(pos.y - y) < 5 && Math.abs(pos.z - z) < 3;
      },
      15_000
    );
  }

  async function findSign(origin) {
    const faces = [
      [1, 0],
      [-1, 0],
      [0, 1],
      [0, -1],
    ];
    for (const [dx, dz] of faces) {
      const block = { x: origin.x + dx, y: origin.y, z: origin.z + dz };
      const reply = await rcon(
        `execute in minecraft:overworld if block ${block.x} ${block.y} ${block.z} minecraft:oak_wall_sign`
      );
      if (passed(reply)) return block;
    }
    return null;
  }

  async function leftClick(bot, block, mode = "packet") {
    await bot.lookAt(block.position.offset(0.5, 0.5, 0.5), true);
    await ctx.sleep(250);
    if (mode === "dig") {
      let digError = "";
      const digging = bot.dig(block, true).catch((err) => {
        digError = err && err.message ? err.message : String(err);
      });
      await ctx.sleep(250);
      try {
        bot.stopDigging();
      } catch (err) {
        digError = digError || err.message;
      }
      await Promise.race([digging, ctx.sleep(800)]);
      if (digError) ctx.note(`dig ${bot.username}: ${digError}`);
      return;
    }
    const sequence = ((bot._b150DigSeq || 0) + 1) & 65535;
    bot._b150DigSeq = sequence;
    try {
      bot.swingArm();
    } catch (err) {
      ctx.note(`swing ${bot.username}: ${err.message}`);
    }
    bot._client.write("block_dig", {
      status: 0,
      location: block.position,
      face: 1,
      sequence,
    });
    bot._client.write("block_dig", {
      status: 1,
      location: block.position,
      face: 1,
      sequence,
    });
  }

  async function closeIfOpen(bot) {
    if (bot && bot.currentWindow) {
      try {
        await bot.closeWindow(bot.currentWindow);
      } catch {
        // already closed
      }
      const started = Date.now();
      while (bot.currentWindow && Date.now() - started < 2_000) {
        await ctx.sleep(50);
      }
      await ctx.sleep(200);
    }
  }

  function waitWindow(bot, ms = 4_000) {
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        bot.removeListener("windowOpen", onOpen);
        reject(new Error("window timeout"));
      }, ms);
      function onOpen(window) {
        clearTimeout(timer);
        resolve(window);
      }
      bot.once("windowOpen", onOpen);
    });
  }

  function playerSlot(window, name) {
    const slots = window.slots || [];
    const start = Number.isInteger(window.inventoryStart)
      ? window.inventoryStart
      : Math.max(0, slots.length - 36);
    for (let i = start; i < slots.length; i += 1) {
      if (slots[i] && slots[i].name === name) return i;
    }
    return -1;
  }

  async function moveInto(bot, window, name, dest) {
    const from = playerSlot(window, name);
    if (from < 0) throw new Error(`no ${name} in ${bot.username} window`);
    await bot.clickWindow(from, 0, 0);
    await ctx.sleep(100);
    await bot.clickWindow(dest, 0, 0);
    await ctx.sleep(150);
  }

  async function takeResult(bot, window, slot, ms = 4_000) {
    const started = Date.now();
    while (Date.now() - started < ms) {
      const item = window.slots && window.slots[slot];
      if (item && item.name && item.name !== "air") {
        await bot.clickWindow(slot, 0, 1);
        await ctx.sleep(250);
        return item.name;
      }
      await ctx.sleep(100);
    }
    return null;
  }

  async function openStation(bot, state, expectName, pos) {
    stationPos = pos;
    await rcon(
      `execute in minecraft:overworld run setblock ${pos.x} ${pos.y} ${pos.z} minecraft:${state}`
    );
    const block = await until(
      `${bot.username} sees ${expectName}`,
      () => {
        const b = bot.blockAt(vec(bot, pos.x, pos.y, pos.z));
        return b && b.name === expectName ? b : null;
      },
      6_000
    );
    await bot.lookAt(block.position.offset(0.5, 0.8, 0.5), true);
    await ctx.sleep(200);
    await closeIfOpen(bot);
    const pending = waitWindow(bot, 4_000);
    pending.catch(() => {});
    placeSeq += 1;
    bot._client.write("block_place", {
      hand: "main_hand",
      location: block.position,
      direction: 1,
      cursorX: 0.5,
      cursorY: 0.5,
      cursorZ: 0.5,
      insideBlock: false,
      worldBorderHit: false,
      sequence: placeSeq,
    });
    try {
      return await pending;
    } catch (err) {
      if (bot.currentWindow) return bot.currentWindow;
      throw new Error(`${expectName} window: ${err.message}`);
    }
  }

  try {
    // 1. 起動＆対象7プラグイン確認
    await ctx.step(
      "起動＆7プラグイン確認",
      async () => {
        let version = await rcon("version");
        for (let i = 0; i < 10 && /Checking version/i.test(version) && !/Paper/i.test(version); i += 1) {
          await ctx.sleep(1_000);
          version = await rcon("version");
        }
        if (!/Paper/i.test(version)) {
          throw new Error(`version is not Paper: ${version.slice(0, 200)}`);
        }

        const pluginsReply = await rcon("plugins");
        const missing = EXPECTED_PLUGINS.filter((name) => !pluginsReply.includes(name));
        if (missing.length > 0) {
          throw new Error(`missing plugins: ${missing.join(", ")}; plugins=${pluginsReply}`);
        }

        const scan = ctx.log.scanErrors();
        if (scan.fuguOrViaCount > 0) {
          const sample = scan.lines.filter((l) => l.fuguOrVia).slice(0, 3).map((l) => l.text).join(" || ");
          throw new Error(`startup fugu/via errors: ${sample}`);
        }

        bot1 = await ctx.bots.join(BOT1, 90_000);
        bot2 = await ctx.bots.join(BOT2, 90_000);
        bot1.physicsEnabled = false;
        bot2.physicsEnabled = false;
        attachChat(bot1);
        attachChat(bot2);

        for (const name of [BOT1, BOT2]) {
          await rcon(`deop ${name}`);
          await rcon(`gamemode survival ${name}`);
          await rcon(`effect give ${name} minecraft:slow_falling 1000000 0 true`);
          await rcon(`effect give ${name} minecraft:resistance 1000000 4 true`);
        }
        await ctx.sleep(1_000);
        return `7 plugins OK; fuguViaErr=${scan.fuguOrViaCount}; joined ${BOT1}, ${BOT2}`;
      },
      180_000
    );

    // テスト足場の確保
    let spot = null;
    for (const [x, y, z] of SHOP_SPOTS) {
      await rcon(`execute in minecraft:overworld run forceload add ${x} ${z}`);
      forceload = { x, z };
      await ctx.sleep(400);
      const checks = await Promise.all([
        rcon(`execute in minecraft:overworld if block ${x} ${y - 1} ${z} minecraft:air`),
        rcon(`execute in minecraft:overworld if block ${x} ${y} ${z} minecraft:air`),
        rcon(`execute in minecraft:overworld if block ${x + 1} ${y} ${z} minecraft:air`),
        rcon(`execute in minecraft:overworld if block ${x - 1} ${y} ${z} minecraft:air`),
        rcon(`execute in minecraft:overworld if block ${x} ${y} ${z + 1} minecraft:air`),
        rcon(`execute in minecraft:overworld if block ${x} ${y} ${z - 1} minecraft:air`),
      ]);
      if (checks.every(passed)) {
        spot = { x, y, z };
        break;
      }
      await rcon(`execute in minecraft:overworld run forceload remove ${x} ${z}`);
      forceload = null;
    }
    if (!spot) throw new Error("no clear spot for B-150 test platform");

    platform = { x1: spot.x - 3, y: spot.y - 1, z1: spot.z - 3, x2: spot.x + 3, z2: spot.z + 3 };
    await rcon(
      `execute in minecraft:overworld run fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:stone`
    );

    // 2. FuguEnchantBridge: Lv2048アイテム付与＋Overworld岩盤破壊拒否
    await ctx.step(
      "Lv2048付与とOW岩盤破壊拒否",
      async () => {
        await clearBot(bot1);
        const giveReply = await rcon(`fuguenchant give diamond_pickaxe efficiency 2048 ${BOT1}`);
        ctx.note(`fuguenchant give -> ${giveReply}`);
        if (!giveReply.includes("2048")) {
          throw new Error(`unexpected fuguenchant give reply: ${giveReply}`);
        }
        await waitCount(bot1, "diamond_pickaxe", 1);

        bedrockPos = { x: spot.x + 1, y: spot.y, z: spot.z };
        const placed = await rcon(
          `execute in minecraft:overworld run setblock ${bedrockPos.x} ${bedrockPos.y} ${bedrockPos.z} minecraft:bedrock`
        );
        if (!/Changed the block/i.test(placed)) {
          throw new Error(`bedrock setblock failed: ${placed}`);
        }

        await rcon(
          `execute in minecraft:overworld run tp ${BOT1} ${spot.x - 1 + 0.5} ${spot.y} ${spot.z + 0.5}`
        );
        await waitPos(bot1, spot.x - 1 + 0.5, spot.y, spot.z + 0.5);
        const block = await until(
          "bot1 sees bedrock",
          () => {
            const b = bot1.blockAt(vec(bot1, bedrockPos.x, bedrockPos.y, bedrockPos.z));
            return b && b.name === "bedrock" ? b : null;
          },
          10_000
        );

        bot1.setQuickBarSlot(0);
        await equip(bot1, "diamond_pickaxe");
        await leftClick(bot1, block, "packet");
        await leftClick(bot1, block, "dig");
        await ctx.sleep(600);

        const intact = await rcon(
          `execute in minecraft:overworld if block ${bedrockPos.x} ${bedrockPos.y} ${bedrockPos.z} minecraft:bedrock`
        );
        if (!passed(intact)) {
          throw new Error(`Overworld bedrock was broken by Lv2048 pickaxe: ${intact}`);
        }
        await ctx.shot(bot1, "ow-bedrock-protected");

        await rcon(
          `execute in minecraft:overworld run setblock ${bedrockPos.x} ${bedrockPos.y} ${bedrockPos.z} minecraft:air`
        );
        bedrockPos = null;
        return `Lv2048 pickaxe received; OW bedrock intact (${intact})`;
      },
      90_000
    );

    // 2b. 金床>255継承と砥石PDC剥離
    await ctx.step(
      "金床>255継承と砥石PDC剥離",
      async () => {
        const stationAt = { x: spot.x + 1, y: spot.y, z: spot.z };
        await clearBot(bot1);
        await rcon(`fuguenchant give diamond_sword sharpness 2048 ${BOT1}`);
        await rcon(`give ${BOT1} minecraft:diamond 1`);
        await rcon(`experience set ${BOT1} 50 levels`);
        await waitCount(bot1, "diamond_sword", 1);
        await waitCount(bot1, "diamond", 1);

        bot1.setQuickBarSlot(0);
        await equip(bot1, "diamond_sword");
        const dmgReply = await rcon(
          `item modify entity ${BOT1} weapon.mainhand {function:"minecraft:set_damage",damage:0.5}`
        );
        ctx.note(`anvil set_damage -> ${dmgReply}`);
        await ctx.sleep(400);

        await rcon(
          `execute in minecraft:overworld run tp ${BOT1} ${spot.x - 1 + 0.5} ${spot.y} ${spot.z + 0.5}`
        );
        await waitPos(bot1, spot.x - 1 + 0.5, spot.y, spot.z + 0.5);

        // 1) Anvil >255 preservation
        const anvilWin = await openStation(bot1, "anvil", "anvil", stationAt);
        try {
          await moveInto(bot1, anvilWin, "diamond_sword", 0);
          await moveInto(bot1, anvilWin, "diamond", 1);
          const anvilTaken = await takeResult(bot1, anvilWin, 2, 4_000);
          if (!anvilTaken) {
            throw new Error("anvil did not offer repair result for Lv2048 sword");
          }
        } finally {
          await closeIfOpen(bot1);
        }

        const anvilSelected = await selectServerItem(bot1, "diamond_sword");
        ctx.note(`anvil selected slot=${anvilSelected.where.kind}.${anvilSelected.where.index} (${anvilSelected.selectedId})`);
        const anvilTrueVal = await rcon(
          `data get entity ${BOT1} SelectedItem.components."minecraft:custom_data".PublicBukkitValues."fugu:enchant_true_sharpness"`
        );
        ctx.note(`anvil true sharpness -> ${anvilTrueVal}`);
        if (
          /no element|found no|error|unknown|incorrect/i.test(anvilTrueVal)
          || !/\b2048\b/.test(anvilTrueVal)
        ) {
          throw new Error(`anvil did not preserve fugu:enchant_true_sharpness=2048: ${anvilTrueVal}`);
        }
        await ctx.shot(bot1, "anvil-2048-kept");

        // 2) Grindstone disenchant & PDC strip
        const grindWin = await openStation(bot1, "grindstone[face=floor]", "grindstone", stationAt);
        try {
          await moveInto(bot1, grindWin, "diamond_sword", 0);
          const grindTaken = await takeResult(bot1, grindWin, 2, 4_000);
          if (!grindTaken) {
            throw new Error("grindstone did not offer disenchant result for Lv2048 sword");
          }
        } finally {
          await closeIfOpen(bot1);
        }

        const grindSelected = await selectServerItem(bot1, "diamond_sword");
        if (!grindSelected.selectedId.includes("minecraft:diamond_sword")) {
          throw new Error(`grindstone SelectedItem.id mismatch: ${grindSelected.selectedId}`);
        }
        const enchComp = await rcon(
          `data get entity ${BOT1} SelectedItem.components."minecraft:enchantments"`
        );
        const customComp = await rcon(
          `data get entity ${BOT1} SelectedItem.components."minecraft:custom_data"`
        );
        const loreComp = await rcon(
          `data get entity ${BOT1} SelectedItem.components."minecraft:lore"`
        );
        const dmgComp = await rcon(
          `data get entity ${BOT1} SelectedItem.components."minecraft:damage"`
        );
        ctx.note(`grindstone slot -> ${grindSelected.where.kind}.${grindSelected.where.index}`);
        ctx.note(`grindstone SelectedItem.id -> ${grindSelected.selectedId}`);
        ctx.note(`grindstone enchantments -> ${enchComp}`);
        ctx.note(`grindstone custom_data -> ${customComp}`);
        ctx.note(`grindstone lore -> ${loreComp}`);
        ctx.note(`grindstone damage -> ${dmgComp}`);

        if (/sharpness/i.test(enchComp)) {
          throw new Error(`grindstone left minecraft:enchantments sharpness: ${enchComp}`);
        }
        if (/sharpness|enchant_true_|stat_lore_sig/i.test(customComp)) {
          throw new Error(`grindstone left custom_data PDC: ${customComp}`);
        }
        if (/sharpness|実効/i.test(loreComp)) {
          throw new Error(`grindstone left lore: ${loreComp}`);
        }
        if (/no element|found no|error|unknown|incorrect/i.test(dmgComp) || !/\d+/.test(dmgComp)) {
          throw new Error(`grindstone result missing expected repaired damage component: ${dmgComp}`);
        }
        await ctx.shot(bot1, "grindstone-stripped");

        await rcon(
          `execute in minecraft:overworld run setblock ${stationAt.x} ${stationAt.y} ${stationAt.z} minecraft:air`
        );
        stationPos = null;
        return `anvil=2048; grindstone stripped (${enchComp})`;
      },
      120_000
    );

    // 3. FuguAuction: Lv2048装備の /auction sell ＋ /auction info 真レベル確認 ＋ /auction cancel
    await ctx.step(
      "Auction Lv2048出品と/auction info真Lv確認",
      async () => {
        await clearBot(bot1);
        const giveSword = await rcon(`fuguenchant give diamond_sword sharpness 2048 ${BOT1}`);
        ctx.note(`auction sword -> ${giveSword}`);
        await waitCount(bot1, "diamond_sword", 1);
        bot1.setQuickBarSlot(0);
        await equip(bot1, "diamond_sword");

        const bot2Mark = chatLines(bot2).length;
        const sellReply = await command(
          bot1,
          "/auction sell 10",
          (t) => t.includes("後に入札開始") || t.includes("が出品") || t.includes("進行中"),
          20_000
        );
        if (!sellReply.includes("後に入札開始") && !sellReply.includes("が出品")) {
          throw new Error(`/auction sell failed: ${sellReply}`);
        }
        const announceLine = await until(
          "bot2 sees auction announce",
          () => chatLines(bot2).slice(bot2Mark).find((l) => l.includes("が出品")),
          10_000
        );
        ctx.note(`bot2 announce -> ${announceLine}`);

        const infoLines = await collectCommand(bot2, "/auction info", 3_000);
        const infoJoined = infoLines.join(" | ");
        ctx.note(`/auction info -> ${infoJoined}`);
        if (!infoJoined.includes("2048")) {
          throw new Error(`/auction info missing true level 2048: ${infoJoined}`);
        }
        await ctx.shot(bot2, "auction-info-2048");

        const cancelReply = await command(
          bot1,
          "/auction cancel",
          (t) => t.includes("取り消しました"),
          20_000
        );
        await waitCount(bot1, "diamond_sword", 1);
        return `announce=(${announceLine}) | info=(${infoJoined}) | cancel=(${cancelReply})`;
      },
      120_000
    );

    // 4. FuguSignShop: 高リスク Lv2048 品の2クリック確認＋購入成立＋無印メタすり替え拒否
    await ctx.step(
      "SignShop 2クリック確認と無印すり替え拒否",
      async () => {
        await ensureBalance(bot2, 100);
        await rcon(`deop ${BOT1}`);
        await rcon(`deop ${BOT2}`);
        await clearBot(bot1);
        await clearBot(bot2);

        chest = { x: spot.x, y: spot.y, z: spot.z };
        const placedChest = await rcon(
          `execute in minecraft:overworld run setblock ${chest.x} ${chest.y} ${chest.z} minecraft:chest`
        );
        if (!/Changed the block/i.test(placedChest)) {
          throw new Error(`chest setblock failed: ${placedChest}`);
        }

        await rcon(`fuguenchant give diamond_sword sharpness 2048 ${BOT1}`);
        await rcon(`fuguenchant give diamond_sword sharpness 2048 ${BOT1}`);
        await waitCount(bot1, "diamond_sword", 2);

        await rcon(
          `execute in minecraft:overworld run tp ${BOT1} ${chest.x + 2.5} ${chest.y} ${chest.z + 0.5}`
        );
        await waitPos(bot1, chest.x + 2.5, chest.y, chest.z + 0.5);
        const chestBlock1 = await until(
          "bot1 sees shop chest",
          () => {
            const b = bot1.blockAt(vec(bot1, chest.x, chest.y, chest.z));
            return b && b.name.includes("chest") ? b : null;
          },
          10_000
        );
        await bot1.lookAt(chestBlock1.position.offset(0.5, 0.5, 0.5), true);
        await ctx.sleep(300);

        const chestWin = await bot1.openContainer(chestBlock1);
        await ctx.sleep(400);
        const bottomStart = Number.isFinite(chestWin.inventoryStart)
          ? chestWin.inventoryStart
          : Math.max(0, (chestWin.slots || []).length - 36);
        let swordSlot = -1;
        for (let i = bottomStart; i < (chestWin.slots || []).length; i += 1) {
          if (chestWin.slots[i] && chestWin.slots[i].name === "diamond_sword") {
            swordSlot = i;
            break;
          }
        }
        if (swordSlot < 0) {
          throw new Error("Lv2048 diamond_sword not found in bot1 container view");
        }
        await bot1.clickWindow(swordSlot, 0, 1);
        await ctx.sleep(500);
        await closeIfOpen(bot1);
        await until("bot1 keeps 1 sword after deposit", () => countItem(bot1, "diamond_sword") === 1, 8_000);

        const chestData = await rcon(`data get block ${chest.x} ${chest.y} ${chest.z} Items`);
        if (!chestData.includes("minecraft:diamond_sword")) {
          throw new Error(`chest missing deposited diamond_sword: ${chestData}`);
        }

        bot1.setQuickBarSlot(0);
        await equip(bot1, "diamond_sword");
        const stands = [
          [2, 0],
          [-2, 0],
          [0, 2],
          [0, -2],
        ];
        let created = "";
        for (const [dx, dz] of stands) {
          const sx = chest.x + dx;
          const sz = chest.z + dz;
          await rcon(`execute in minecraft:overworld run tp ${BOT1} ${sx + 0.5} ${chest.y} ${sz + 0.5}`);
          await waitPos(bot1, sx + 0.5, chest.y, sz + 0.5);
          await bot1.lookAt(vec(bot1, chest.x + 0.5, chest.y + 0.5, chest.z + 0.5), true);
          await ctx.sleep(400);
          created = await command(
            bot1,
            "/fugushop create 10 販売",
            (t) => /店を作成しました|見てください|手に持って|空きがありません|既に店|価格が不正/.test(t)
          );
          ctx.note(`fugushop create (${sx},${sz}) -> ${created}`);
          if (created.includes("店を作成しました")) break;
          if (created.includes("既に店")) {
            await command(bot1, "/fugushop remove", (t) => /削除しました|見つかりません|見てください/.test(t));
          }
        }
        if (!created.includes("店を作成しました")) {
          throw new Error(`shop create failed: ${created}`);
        }
        shopReady = true;
        sign = await findSign(chest);
        if (!sign) throw new Error("sign not placed beside shop chest");

        // 看板ではない位置から bot2 がチェストを操作する
        const standCandidates = [
          [2, 0],
          [-2, 0],
          [0, 2],
          [0, -2],
        ];
        let bot2Pos = { x: chest.x + 2.5, y: chest.y, z: chest.z + 0.5 };
        for (const [dx, dz] of standCandidates) {
          const nx = chest.x + Math.sign(dx);
          const nz = chest.z + Math.sign(dz);
          if (nx !== sign.x || nz !== sign.z) {
            bot2Pos = { x: chest.x + dx + 0.5, y: chest.y, z: chest.z + dz + 0.5 };
            break;
          }
        }
        await rcon(`execute in minecraft:overworld run tp ${BOT2} ${bot2Pos.x} ${bot2Pos.y} ${bot2Pos.z}`);
        await waitPos(bot2, bot2Pos.x, bot2Pos.y, bot2Pos.z);
        const chestBlock2 = await until(
          "bot2 sees shop chest",
          () => {
            const b = bot2.blockAt(vec(bot2, chest.x, chest.y, chest.z));
            return b && b.name.includes("chest") ? b : null;
          },
          10_000
        );

        // 4a. 右クリック検査: 要2クリック確認＋2048詳細表示＆チェストが開かないこと
        let chestOpened = false;
        const onUnexpectedOpen = () => {
          chestOpened = true;
        };
        bot2.on("windowOpen", onUnexpectedOpen);
        try {
          await bot2.lookAt(chestBlock2.position.offset(0.5, 0.5, 0.5), true);
          await ctx.sleep(300);
          const rclickMark = chatLines(bot2).length;
          placeSeq += 1;
          bot2._client.write("block_place", {
            hand: "main_hand",
            location: chestBlock2.position,
            direction: 1,
            cursorX: 0.5,
            cursorY: 0.5,
            cursorZ: 0.5,
            insideBlock: false,
            worldBorderHit: false,
            sequence: placeSeq,
          });
          await until(
            "bot2 right-click inspection 2048",
            () => {
              const joined = chatLines(bot2).slice(rclickMark).join(" | ");
              return joined.includes("要2クリック確認") && joined.includes("2048");
            },
            10_000
          );
          await ctx.sleep(600);
          if (chestOpened || bot2.currentWindow) {
            throw new Error("non-owner opened protected shop chest via right-click");
          }
        } finally {
          bot2.removeListener("windowOpen", onUnexpectedOpen);
        }

        // 4b. 1回目左クリック: 購入確認警告のみ（購入成立しない）
        const balBeforeWarn = await balanceOf(bot2);
        const warnMark = chatLines(bot2).length;
        let firstClickAt = Date.now();
        await leftClick(bot2, chestBlock2, "packet");
        await until(
          "bot2 1st click confirm prompt",
          () => {
            const joined = chatLines(bot2).slice(warnMark).join(" | ");
            return (
              joined.includes("[購入確認]")
              && joined.includes("5秒以内にもう一度左クリックで購入確定")
            );
          },
          10_000
        );
        await ctx.sleep(500);
        const warnSlice = chatLines(bot2).slice(warnMark);
        if (warnSlice.some((l) => l.includes("購入:"))) {
          throw new Error(`1st click purchased high-risk item without confirm: ${warnSlice.join(" | ")}`);
        }
        if (countItem(bot2, "diamond_sword") !== 0) {
          throw new Error("bot2 received diamond_sword on 1st click");
        }
        await ctx.shot(bot2, "signshop-2click-warn");

        // 4c. 5秒以内の2回目左クリックで購入成立
        if (Date.now() - firstClickAt > 3_200) {
          // スクリーンショット撮影で 3.2s 超経過していた場合は 5s 満了後に再度 1回目→即2回目を実施
          await ctx.sleep(2_500);
          const rearmMark = chatLines(bot2).length;
          firstClickAt = Date.now();
          await leftClick(bot2, chestBlock2, "packet");
          await until(
            "bot2 rearm confirm prompt",
            () => chatLines(bot2).slice(rearmMark).some((l) => l.includes("[購入確認]")),
            10_000
          );
        }
        const buyerMark = chatLines(bot2).length;
        const ownerMark = chatLines(bot1).length;
        await leftClick(bot2, chestBlock2, "packet");
        const bought = await until(
          "signshop 2nd-click buy chat",
          () => chatLines(bot2).slice(buyerMark).find((l) => l.includes("購入:")),
          12_000
        );
        const sold = await until(
          "signshop 2nd-click sale chat",
          () => chatLines(bot1).slice(ownerMark).find((l) => l.includes("売上:")),
          10_000
        );
        await waitCount(bot2, "diamond_sword", 1);
        await ctx.shot(bot2, "signshop-2click-bought");

        // 4d. チェスト中身を無印 diamond_sword にすり替え → 在庫不一致で購入拒否
        await rcon(`item replace block ${chest.x} ${chest.y} ${chest.z} container.0 with minecraft:diamond_sword 1`);
        await ctx.sleep(6_000);
        const mismatchWarnMark = chatLines(bot2).length;
        await leftClick(bot2, chestBlock2, "packet");
        await until(
          "bot2 mismatch 1st click prompt",
          () => chatLines(bot2).slice(mismatchWarnMark).some((l) => l.includes("[購入確認]")),
          10_000
        );
        const mismatchBuyMark = chatLines(bot2).length;
        await leftClick(bot2, chestBlock2, "packet");
        const stockRejected = await until(
          "bot2 mismatch rejected",
          () =>
            chatLines(bot2)
              .slice(mismatchBuyMark)
              .find((l) => l.includes("在庫") || l.includes("購入:")),
          10_000
        );
        if (!stockRejected.includes("在庫") || stockRejected.includes("購入:")) {
          throw new Error(`plain sword was NOT rejected by stock check: ${stockRejected}`);
        }
        if (countItem(bot2, "diamond_sword") !== 1) {
          throw new Error(`bot2 sword count changed on mismatch: ${countItem(bot2, "diamond_sword")}`);
        }

        return `balBefore=${balBeforeWarn} | bought=(${bought}) | sold=(${sold}) | mismatch=(${stockRejected})`;
      },
      180_000
    );

    // 5. 最終ログ検証
    await ctx.step(
      "最終エラーログ検証",
      async () => {
        const scan = ctx.log.scanErrors();
        if (scan.fuguOrViaCount > 0) {
          const sample = scan.lines.filter((l) => l.fuguOrVia).slice(0, 5).map((l) => l.text).join(" || ");
          throw new Error(`final fugu/via errors=${scan.fuguOrViaCount}: ${sample}`);
        }
        return `fuguOrViaCount=${scan.fuguOrViaCount}`;
      },
      30_000
    );
  } finally {
    for (const name of [BOT1, BOT2]) {
      try {
        await rcon(`deop ${name}`);
      } catch (err) {
        ctx.note(`finally deop ${name}: ${err.message}`);
      }
    }
    try {
      await closeIfOpen(bot1);
      await closeIfOpen(bot2);
    } catch {
      // ignore
    }
    if (shopReady && bot1 && chest) {
      try {
        await rcon(`execute in minecraft:overworld run tp ${BOT1} ${chest.x + 2.5} ${chest.y} ${chest.z + 0.5}`);
        await ctx.sleep(400);
        if (bot1.entity) {
          await bot1.lookAt(vec(bot1, chest.x + 0.5, chest.y + 0.5, chest.z + 0.5), true);
        }
        const removed = await command(
          bot1,
          "/fugushop remove",
          (t) => /削除しました|見つかりません|見てください/.test(t),
          15_000
        );
        ctx.note(`finally fugushop remove: ${removed}`);
      } catch (err) {
        ctx.note(`finally fugushop remove failed: ${err.message}`);
      }
    }
    try {
      if (forceload) {
        await rcon(`execute in minecraft:overworld run forceload add ${forceload.x} ${forceload.z}`);
        await ctx.sleep(300);
      }
      if (bedrockPos) {
        await rcon(
          `execute in minecraft:overworld run setblock ${bedrockPos.x} ${bedrockPos.y} ${bedrockPos.z} minecraft:air`
        );
      }
      if (stationPos) {
        await rcon(
          `execute in minecraft:overworld run setblock ${stationPos.x} ${stationPos.y} ${stationPos.z} minecraft:air`
        );
      }
      if (chest) {
        await rcon(
          `execute in minecraft:overworld positioned ${chest.x} ${chest.y} ${chest.z} run kill @e[type=minecraft:item_display,distance=..4]`
        );
        await rcon(
          `execute in minecraft:overworld positioned ${chest.x} ${chest.y} ${chest.z} run kill @e[type=minecraft:text_display,distance=..4]`
        );
        await rcon(`execute in minecraft:overworld run setblock ${chest.x} ${chest.y} ${chest.z} minecraft:air`);
      }
      if (sign) {
        await rcon(`execute in minecraft:overworld run setblock ${sign.x} ${sign.y} ${sign.z} minecraft:air`);
      }
      if (platform) {
        await rcon(
          `execute in minecraft:overworld run fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:air`
        );
      }
      if (forceload) {
        await rcon(`execute in minecraft:overworld run forceload remove ${forceload.x} ${forceload.z}`);
      }
    } catch (err) {
      ctx.note(`finally block cleanup failed: ${err.message}`);
    }
    for (const name of [BOT1, BOT2]) {
      try {
        await rcon(`clear ${name}`);
        await rcon(`effect clear ${name}`);
        await rcon(`gamemode survival ${name}`);
      } catch (err) {
        ctx.note(`finally reset ${name}: ${err.message}`);
      }
    }
    for (const chat of chats.values()) {
      try {
        chat.stop();
      } catch {
        // already detached
      }
    }
  }
}
