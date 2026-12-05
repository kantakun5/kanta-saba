// B-153 (Wave 2 2048LV エンチャント改修) 実機ライブ検証シナリオ
// 1. 起動＆プラグイン確認 (FuguEnchantBridge, FuguGacha, FuguCore)
// 2. ENCHANTED_BOOK Lv2048 付与＆金床継承 (stored_enchantments + lore + anvil)
// 3. Paper 26.2 新エンチャ LUNGE（突進）Lv2048 槍付与＆安全上限ロー確認
// 4. Protection Lv2048 装備でも /kill（KILL 不可防御）貫通確認
// 5. 最終エラーログ検証 (fuguOrViaCount === 0)

export const budgetMs = 6 * 60 * 1000;

const BOT1 = "fugubot1";
const EXPECTED_PLUGINS = ["FuguEnchantBridge", "FuguGacha", "FuguCore"];
const SPOTS = [
  [36000, 200, 36000],
  [36000, 160, 36000],
  [37000, 200, 37000],
];

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

function passed(text) {
  return /passed|成功/i.test(strip(text));
}

function missingData(text) {
  return /no element|found no|error|unknown|incorrect/i.test(strip(text));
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
  let bot1 = null;
  let forceload = null;
  let platform = null;
  let stationPos = null;
  let placeSeq = 1;

  async function rcon(cmd) {
    return strip(await ctx.rcon.command(cmd));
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
    const hotbarSlot = where.kind === "hotbar" ? where.index : 0;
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

  async function readSelectedLoreLines(bot, maxLines = 6) {
    const lines = [];
    for (let i = 0; i < maxLines; i += 1) {
      const line = await rcon(
        `data get entity ${bot.username} SelectedItem.components."minecraft:lore"[${i}]`
      );
      if (missingData(line)) break;
      lines.push(line);
    }
    return lines;
  }

  let spot = null;

  try {
    // 1. 起動＆プラグイン確認
    await ctx.step(
      "起動＆プラグイン確認",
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
        bot1.physicsEnabled = false;
        await rcon(`deop ${BOT1}`);
        await rcon(`gamemode survival ${BOT1}`);
        await rcon(`effect give ${BOT1} minecraft:slow_falling 1000000 0 true`);
        await rcon(`effect give ${BOT1} minecraft:resistance 1000000 4 true`);

        for (const [x, y, z] of SPOTS) {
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
        if (!spot) throw new Error("no clear spot for B-153 test platform");

        platform = { x1: spot.x - 3, y: spot.y - 1, z1: spot.z - 3, x2: spot.x + 3, z2: spot.z + 3 };
        await rcon(
          `execute in minecraft:overworld run fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:stone`
        );
        await rcon(
          `execute in minecraft:overworld run tp ${BOT1} ${spot.x - 1 + 0.5} ${spot.y} ${spot.z + 0.5}`
        );
        await waitPos(bot1, spot.x - 1 + 0.5, spot.y, spot.z + 0.5);
        return `Paper+3 plugins OK; fuguViaErr=${scan.fuguOrViaCount}; spot=(${spot.x},${spot.y},${spot.z})`;
      },
      150_000
    );

    // 2. ENCHANTED_BOOK Lv2048 付与＆金床継承
    await ctx.step(
      "ENCHANTED_BOOK Lv2048 付与＆金床継承",
      async () => {
        await clearBot(bot1);
        const giveBook = await rcon(`fuguenchant give enchanted_book sharpness 2048 ${BOT1}`);
        ctx.note(`fuguenchant give book -> ${giveBook}`);
        await waitCount(bot1, "enchanted_book", 1);

        const bookSelected = await selectServerItem(bot1, "enchanted_book");
        if (!bookSelected.selectedId.includes("minecraft:enchanted_book")) {
          throw new Error(`book SelectedItem.id mismatch: ${bookSelected.selectedId}`);
        }

        const storedComp = await rcon(
          `data get entity ${BOT1} SelectedItem.components."minecraft:stored_enchantments"`
        );
        const directComp = await rcon(
          `data get entity ${BOT1} SelectedItem.components."minecraft:enchantments"`
        );
        const trueSharp = await rcon(
          `data get entity ${BOT1} SelectedItem.components."minecraft:custom_data".PublicBukkitValues."fugu:enchant_true_sharpness"`
        );
        const bookLore = await rcon(
          `data get entity ${BOT1} SelectedItem.components."minecraft:lore"`
        );
        ctx.note(`book stored_enchantments -> ${storedComp}`);
        ctx.note(`book direct enchantments -> ${directComp}`);
        ctx.note(`book fugu:enchant_true_sharpness -> ${trueSharp}`);
        ctx.note(`book lore -> ${bookLore}`);

        if (missingData(storedComp) || !/sharpness/i.test(storedComp)) {
          throw new Error(`book missing stored_enchantments sharpness: ${storedComp}`);
        }
        if (/sharpness/i.test(directComp)) {
          throw new Error(`book unexpectedly used direct enchantments: ${directComp}`);
        }
        if (missingData(trueSharp) || !/\b2048\b/.test(trueSharp)) {
          throw new Error(`book missing fugu:enchant_true_sharpness=2048: ${trueSharp}`);
        }
        if (missingData(bookLore)) {
          throw new Error(`book missing lore component: ${bookLore}`);
        }
        await ctx.shot(bot1, "book-2048-stored");

        await rcon(`give ${BOT1} minecraft:diamond_sword 1`);
        await rcon(`experience set ${BOT1} 50 levels`);
        await waitCount(bot1, "diamond_sword", 1);

        const stationAt = { x: spot.x + 1, y: spot.y, z: spot.z };
        await rcon(
          `execute in minecraft:overworld run tp ${BOT1} ${spot.x - 1 + 0.5} ${spot.y} ${spot.z + 0.5}`
        );
        await waitPos(bot1, spot.x - 1 + 0.5, spot.y, spot.z + 0.5);

        const anvilWin = await openStation(bot1, "anvil", "anvil", stationAt);
        try {
          await moveInto(bot1, anvilWin, "diamond_sword", 0);
          await moveInto(bot1, anvilWin, "enchanted_book", 1);
          const taken = await takeResult(bot1, anvilWin, 2, 4_000);
          if (!taken) {
            throw new Error("anvil did not produce result for diamond_sword + Lv2048 enchanted_book");
          }
        } finally {
          await closeIfOpen(bot1);
        }
        await rcon(
          `execute in minecraft:overworld run setblock ${stationAt.x} ${stationAt.y} ${stationAt.z} minecraft:air`
        );
        stationPos = null;

        await selectServerItem(bot1, "diamond_sword");
        const swordTrueSharp = await rcon(
          `data get entity ${BOT1} SelectedItem.components."minecraft:custom_data".PublicBukkitValues."fugu:enchant_true_sharpness"`
        );
        ctx.note(`anvil sword fugu:enchant_true_sharpness -> ${swordTrueSharp}`);
        if (missingData(swordTrueSharp) || !/\b2048\b/.test(swordTrueSharp)) {
          throw new Error(`anvil transfer missing fugu:enchant_true_sharpness=2048: ${swordTrueSharp}`);
        }
        await ctx.shot(bot1, "book-anvil-transferred");
        return `book stored sharpness=2048; anvil transferred (${swordTrueSharp})`;
      },
      90_000
    );

    // 3. Paper 26.2 新エンチャ LUNGE（突進）Lv2048 槍付与＆安全上限ロー確認
    await ctx.step(
      "LUNGE Lv2048 槍付与＆ロー確認",
      async () => {
        await clearBot(bot1);
        const giveSpear = await rcon(`fuguenchant give diamond_spear lunge 2048 ${BOT1}`);
        ctx.note(`fuguenchant give spear -> ${giveSpear}`);
        await waitCount(bot1, "diamond_spear", 1);

        const spearSelected = await selectServerItem(bot1, "diamond_spear");
        if (!spearSelected.selectedId.includes("minecraft:diamond_spear")) {
          throw new Error(`spear SelectedItem.id mismatch: ${spearSelected.selectedId}`);
        }

        const trueLunge = await rcon(
          `data get entity ${BOT1} SelectedItem.components."minecraft:custom_data".PublicBukkitValues."fugu:enchant_true_lunge"`
        );
        const spearLore = await rcon(
          `data get entity ${BOT1} SelectedItem.components."minecraft:lore"`
        );
        ctx.note(`spear fugu:enchant_true_lunge -> ${trueLunge}`);
        if (missingData(trueLunge) || !/\b2048\b/.test(trueLunge)) {
          throw new Error(`spear missing fugu:enchant_true_lunge=2048: ${trueLunge}`);
        }
        if (missingData(spearLore)) {
          throw new Error(`spear missing lore component: ${spearLore}`);
        }
        const loreLines = await readSelectedLoreLines(bot1, 6);
        ctx.note(`spear lore[0..5] -> ${loreLines.join(" | ")}`);
        await ctx.shot(bot1, "spear-lunge-2048");
        return `spear lunge=2048; loreLines=${loreLines.length}`;
      },
      60_000
    );

    // 4. Protection Lv2048 装備でも /kill（KILL 不可防御）貫通確認
    await ctx.step(
      "Protection Lv2048 装備でも /kill 貫通確認",
      async () => {
        await clearBot(bot1);
        await rcon(`effect clear ${BOT1}`);
        const giveChest = await rcon(`fuguenchant give diamond_chestplate protection 2048 ${BOT1}`);
        ctx.note(`fuguenchant give chestplate -> ${giveChest}`);
        await waitCount(bot1, "diamond_chestplate", 1);

        const where = await until(
          `${BOT1} server slot diamond_chestplate`,
          () => findServerSlot(bot1, "diamond_chestplate"),
          6_000
        );
        const srcSlot = `${where.kind}.${where.index}`;
        await rcon(
          `item replace entity ${BOT1} armor.chest from entity ${BOT1} ${srcSlot}`
        );
        await rcon(`item replace entity ${BOT1} ${srcSlot} with minecraft:air`);

        const equipped = await rcon(
          `execute if items entity ${BOT1} armor.chest minecraft:diamond_chestplate`
        );
        if (!passed(equipped)) {
          throw new Error(`diamond_chestplate not equipped in armor.chest: ${equipped}`);
        }

        let died = false;
        let respawned = false;
        const onDeath = () => {
          died = true;
        };
        const onSpawn = () => {
          respawned = true;
        };
        bot1.once("death", onDeath);
        bot1.once("spawn", onSpawn);
        const logMark = ctx.log.length();
        try {
          await rcon(`kill ${BOT1}`);
          await Promise.any([
            until("bot1 death event", () => died, 10_000),
            ctx.log.waitForSince(
              new RegExp(`${BOT1}\\b.*(?:fell|died|was killed|killed)`, "i"),
              10_000,
              logMark
            ),
          ]);
        } finally {
          bot1.removeListener("death", onDeath);
          bot1.removeListener("spawn", onSpawn);
        }

        if (!respawned) {
          try {
            bot1.respawn();
          } catch {
            // auto-respawn may already be in flight
          }
          await until(
            "bot1 respawn",
            () => respawned || (bot1.entity && bot1.health > 0),
            10_000
          ).catch(() => {});
        }

        bot1.physicsEnabled = false;
        await rcon(
          `execute in minecraft:overworld run tp ${BOT1} ${spot.x - 1 + 0.5} ${spot.y} ${spot.z + 0.5}`
        );
        await waitPos(bot1, spot.x - 1 + 0.5, spot.y, spot.z + 0.5);
        await ctx.shot(bot1, "prot-2048-kill-worked");
        return `kill pierced Protection 2048 (botEvent=${died}, respawned=${respawned})`;
      },
      60_000
    );

    // 5. 最終エラーログ検証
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
    try {
      await rcon(`deop ${BOT1}`);
    } catch (err) {
      ctx.note(`finally deop ${BOT1}: ${err.message}`);
    }
    try {
      await closeIfOpen(bot1);
    } catch {
      // ignore
    }
    try {
      if (forceload) {
        await rcon(`execute in minecraft:overworld run forceload add ${forceload.x} ${forceload.z}`);
        await ctx.sleep(300);
      }
      if (stationPos) {
        await rcon(
          `execute in minecraft:overworld run setblock ${stationPos.x} ${stationPos.y} ${stationPos.z} minecraft:air`
        );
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
    try {
      await rcon(`clear ${BOT1}`);
      await rcon(`effect clear ${BOT1}`);
      await rcon(`gamemode survival ${BOT1}`);
    } catch (err) {
      ctx.note(`finally reset ${BOT1}: ${err.message}`);
    }
  }
}
