// B-154 (Wave 3A 2048LV 共通契約・非破壊 Lore・バッグ呪い保護・UI/取引整合) 2-Bot 実機ライブ検証シナリオ
// 1. 起動＆循環依存ゼロ確認 (7プラグイン有効 + FuguCore/FuguEnchantBridge softdepend警告なし)
// 2. 非破壊 Lore マージ＆砥石保持確認 (KeepMeCustomLore + Lv2048 共存 → 砥石後も KeepMeCustomLore 保持)
// 3. FuguBag 呪い預入拒否＆エンチャント禁止確認 (金床エンチャ不可 + VANISHING_CURSE 剣預入拒否)
// 4. 2-bot /trade BINDING_CURSE 拒否＆呪い/Lv2048 警告表示確認
// 5. DeathKeepGui Lv2048 Lore 保持確認
// 6. 最終エラーログ検証 (fuguOrViaCount === 0)

export const budgetMs = 6 * 60 * 1000;

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const COMMAND_GAP_MS = 11_000;

const EXPECTED_PLUGINS = [
  "FuguCore",
  "FuguEnchantBridge",
  "FuguCrafting",
  "FuguBags",
  "FuguPlayerUx",
  "FuguTrade",
  "FuguSignShop",
];

const SPOTS = [
  [37500, 200, 37500],
  [37500, 160, 37500],
  [38500, 200, 38500],
];

const TRADE_CONFIRM_SLOT = 45;
const TRADE_CANCEL_SLOT = 53;
const TRADE_OWN_SLOTS = [
  0, 1, 2, 3,
  9, 10, 11, 12,
  18, 19, 20, 21,
  27, 28, 29, 30,
];
const TRADE_PARTNER_FIRST_SLOT = 5;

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

async function readLoreLines(ctx, botName, maxLines = 10) {
  const lines = [];
  for (let i = 0; i < maxLines; i += 1) {
    const reply = strip(
      await ctx.rcon.command(
        `data get entity ${botName} SelectedItem.components."minecraft:lore"[${i}]`
      )
    );
    if (missingData(reply)) break;
    lines.push(reply);
  }
  return lines.join("\n");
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

function textOf(value) {
  if (value == null) return "";
  if (typeof value === "string") return value;
  if (value instanceof Map) {
    try {
      return JSON.stringify(Array.from(value.entries()));
    } catch {
      return String(value);
    }
  }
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
  if (item.componentMap) parts.push(textOf(item.componentMap));
  if (Array.isArray(item.lore)) parts.push(item.lore.map(textOf).join(" "));
  if (Array.isArray(item.customLore)) parts.push(item.customLore.map(textOf).join(" "));
  return strip(parts.join(" "));
}

function windowTitle(win) {
  const title = win && win.title;
  if (title == null) return "";
  if (typeof title === "string") return strip(title);
  let plain = "";
  try {
    plain = typeof title.toString === "function" ? title.toString() : "";
  } catch {
    plain = "";
  }
  let json = "";
  try {
    json = JSON.stringify(title);
  } catch {
    json = "";
  }
  return strip(`${plain} ${json}`);
}

function liveWindow(bot, win) {
  return (bot && bot.currentWindow) || win;
}

function findBottomSlot(win, name) {
  const slots = (win && win.slots) || [];
  const start = Number.isInteger(win && win.inventoryStart)
    ? win.inventoryStart
    : Math.max(0, slots.length - 36);
  for (let i = start; i < slots.length; i += 1) {
    if (slots[i] && slots[i].name === name) return i;
  }
  return -1;
}

function findBottomSlots(win, name) {
  const slots = (win && win.slots) || [];
  const start = Number.isInteger(win && win.inventoryStart)
    ? win.inventoryStart
    : Math.max(0, slots.length - 36);
  const out = [];
  for (let i = start; i < slots.length; i += 1) {
    if (slots[i] && slots[i].name === name) out.push(i);
  }
  return out;
}

export async function run(ctx) {
  const lastCmd = new Map();
  const chats = new Map();
  let bot1 = null;
  let bot2 = null;
  let forceload = null;
  let platform = null;
  let stationPos = null;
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
    await ctx.sleep(150);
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

  function waitWindow(bot, ms = 6_000) {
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

  function waitWindowTitle(bot, titleSub, ms = 15_000) {
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        bot.removeListener("windowOpen", onOpen);
        reject(new Error(`window timeout waiting for '${titleSub}'`));
      }, ms);
      function onOpen(win) {
        const t = windowTitle(win);
        if (titleSub && !t.includes(titleSub)) return;
        clearTimeout(timer);
        bot.removeListener("windowOpen", onOpen);
        resolve(win);
      }
      bot.on("windowOpen", onOpen);
    });
  }

  async function openByChat(bot, chatText, titleSub) {
    await closeIfOpen(bot);
    await pause(bot);
    const pending = waitWindowTitle(bot, titleSub, 15_000);
    pending.catch(() => {});
    bot.chat(chatText);
    const win = await pending;
    await ctx.sleep(400);
    return win;
  }

  async function moveInto(bot, window, name, dest) {
    const from = findBottomSlot(liveWindow(bot, window), name);
    if (from < 0) throw new Error(`no ${name} in ${bot.username} window`);
    await bot.clickWindow(from, 0, 0);
    await ctx.sleep(100);
    await bot.clickWindow(dest, 0, 0);
    await ctx.sleep(200);
  }

  async function takeResult(bot, window, slot, ms = 4_000) {
    const started = Date.now();
    while (Date.now() - started < ms) {
      const cur = liveWindow(bot, window);
      const item = cur.slots && cur.slots[slot];
      if (item && item.name && item.name !== "air") {
        await bot.clickWindow(slot, 0, 1);
        await ctx.sleep(300);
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

  async function clearStation() {
    if (!stationPos) return;
    await rcon(
      `execute in minecraft:overworld run setblock ${stationPos.x} ${stationPos.y} ${stationPos.z} minecraft:air`
    );
    stationPos = null;
  }

  async function giveSwordWithCustomLore(bot, loreText) {
    const specs = [
      `diamond_sword[minecraft:lore=['{"text":"${loreText}","italic":false}']]`,
      `diamond_sword[minecraft:lore=[{text:"${loreText}",italic:false}]]`,
      `diamond_sword[minecraft:lore=["${loreText}"]]`,
    ];
    let lastErr = "";
    for (const spec of specs) {
      const reply = await rcon(`give ${bot.username} ${spec} 1`);
      if (!/Unknown|Error|Expected|Incorrect|Malformed|不明|構文/i.test(reply)) {
        await waitCount(bot, "diamond_sword", 1);
        return reply;
      }
      lastErr = reply;
    }
    throw new Error(`give custom lore sword failed: ${lastErr}`);
  }

  let spot = null;

  try {
    // 1. 起動＆循環依存ゼロ確認
    await ctx.step(
      "起動＆循環依存ゼロ確認",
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
          const sample = scan.lines
            .filter((l) => l.fuguOrVia)
            .slice(0, 3)
            .map((l) => l.text)
            .join(" || ");
          throw new Error(`startup fugu/via errors: ${sample}`);
        }

        const startupLog = ctx.log.textSince(0);
        const softDepWarnings = startupLog
          .split(/\r?\n/)
          .filter(
            (line) =>
              /which is not a depend or softdepend/i.test(line)
              && /(FuguCore|FuguEnchantBridge)/.test(line)
          );
        if (softDepWarnings.length > 0) {
          throw new Error(`softdepend/circular warning: ${softDepWarnings.slice(0, 3).join(" || ")}`);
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
          await rcon(`clear ${name}`);
        }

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
        if (!spot) throw new Error("no clear spot for B-154 test platform");

        platform = { x1: spot.x - 3, y: spot.y - 1, z1: spot.z - 3, x2: spot.x + 3, z2: spot.z + 3 };
        await rcon(
          `execute in minecraft:overworld run fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:stone`
        );
        await rcon(
          `execute in minecraft:overworld run tp ${BOT1} ${spot.x - 1 + 0.5} ${spot.y} ${spot.z + 0.5}`
        );
        await rcon(
          `execute in minecraft:overworld run tp ${BOT2} ${spot.x - 1 + 0.5} ${spot.y} ${spot.z + 2.5}`
        );
        await waitPos(bot1, spot.x - 1 + 0.5, spot.y, spot.z + 0.5);
        await waitPos(bot2, spot.x - 1 + 0.5, spot.y, spot.z + 2.5);
        return `7 plugins OK; softdepWarn=0; fuguViaErr=${scan.fuguOrViaCount}; spot=(${spot.x},${spot.y},${spot.z})`;
      },
      180_000
    );

    // 2. 非破壊 Lore マージ＆砥石保持確認
    await ctx.step(
      "非破壊Loreマージ＆砥石保持確認",
      async () => {
        const stationAt = { x: spot.x + 1, y: spot.y, z: spot.z };
        await clearBot(bot1);
        const giveCustom = await giveSwordWithCustomLore(bot1, "KeepMeCustomLore");
        ctx.note(`custom sword -> ${giveCustom}`);
        const giveBook = await rcon(`fuguenchant give enchanted_book sharpness 2048 ${BOT1}`);
        ctx.note(`lv2048 book -> ${giveBook}`);
        await waitCount(bot1, "enchanted_book", 1);
        await rcon(`experience set ${BOT1} 80 levels`);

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
            throw new Error("anvil did not produce result for custom-lore sword + Lv2048 book");
          }
        } finally {
          await closeIfOpen(bot1);
        }

        await selectServerItem(bot1, "diamond_sword");
        const anvilTrueVal = await rcon(
          `data get entity ${BOT1} SelectedItem.components."minecraft:custom_data".PublicBukkitValues."fugu:enchant_true_sharpness"`
        );
        const anvilLore = await readLoreLines(ctx, BOT1, 10);
        ctx.note(`anvil true sharpness -> ${anvilTrueVal}`);
        ctx.note(`anvil lore -> ${anvilLore}`);
        if (missingData(anvilTrueVal) || !/\b2048\b/.test(anvilTrueVal)) {
          throw new Error(`anvil missing fugu:enchant_true_sharpness=2048: ${anvilTrueVal}`);
        }
        if (
          !anvilLore
          || !anvilLore.includes("KeepMeCustomLore")
          || !anvilLore.includes("Lv2048")
        ) {
          throw new Error(`anvil lore missing KeepMeCustomLore or Lv2048: ${anvilLore}`);
        }
        if (anvilLore.includes("fuguenchantbridge/stat_lore")) {
          ctx.note("anvil lore verified insertion=fuguenchantbridge/stat_lore");
        }
        await ctx.shot(bot1, "01-nondestructive-anvil-merge");

        const grindWin = await openStation(bot1, "grindstone[face=floor]", "grindstone", stationAt);
        try {
          await moveInto(bot1, grindWin, "diamond_sword", 0);
          const taken = await takeResult(bot1, grindWin, 2, 4_000);
          if (!taken) {
            throw new Error("grindstone did not offer result for merged sword");
          }
        } finally {
          await closeIfOpen(bot1);
        }
        await clearStation();

        await selectServerItem(bot1, "diamond_sword");
        const grindSharpness = await rcon(
          `data get entity ${BOT1} SelectedItem.components."minecraft:enchantments"."minecraft:sharpness"`
        );
        const grindTrueSharp = await rcon(
          `data get entity ${BOT1} SelectedItem.components."minecraft:custom_data".PublicBukkitValues."fugu:enchant_true_sharpness"`
        );
        const grindSigFugu = await rcon(
          `data get entity ${BOT1} SelectedItem.components."minecraft:custom_data".PublicBukkitValues."fugu:stat_lore_sig"`
        );
        const grindSigBridge = await rcon(
          `data get entity ${BOT1} SelectedItem.components."minecraft:custom_data".PublicBukkitValues."fuguenchantbridge:stat_lore_sig"`
        );
        const grindLore = await readLoreLines(ctx, BOT1, 10);
        ctx.note(`grindstone sharpness -> ${grindSharpness}`);
        ctx.note(`grindstone true_sharpness -> ${grindTrueSharp}`);
        ctx.note(`grindstone stat_lore_sig -> fugu=${grindSigFugu} bridge=${grindSigBridge}`);
        ctx.note(`grindstone lore -> ${grindLore}`);

        if (!missingData(grindSharpness)) {
          throw new Error(`grindstone left sharpness in minecraft:enchantments: ${grindSharpness}`);
        }
        if (!missingData(grindTrueSharp) || !missingData(grindSigFugu) || !missingData(grindSigBridge)) {
          throw new Error(
            `grindstone left true enchant PDC: sharp=${grindTrueSharp} fuguSig=${grindSigFugu} bridgeSig=${grindSigBridge}`
          );
        }
        if (!grindLore || !grindLore.includes("KeepMeCustomLore")) {
          throw new Error(`grindstone stripped KeepMeCustomLore: ${grindLore}`);
        }
        if (/Lv2048|✦/i.test(grindLore)) {
          throw new Error(`grindstone left bridge stat lore: ${grindLore}`);
        }
        await ctx.shot(bot1, "02-nondestructive-grindstone-keep");
        return `anvil merged KeepMeCustomLore+Lv2048; grindstone stripped enchants & kept KeepMeCustomLore`;
      },
      90_000
    );

    // 3. FuguBag 呪い預入拒否＆エンチャント禁止確認
    await ctx.step(
      "FuguBag 呪い預入拒否＆エンチャント禁止確認",
      async () => {
        const stationAt = { x: spot.x + 1, y: spot.y, z: spot.z };
        await clearBot(bot1);
        const bagGive1 = await rcon(`bag give ${BOT1} common`);
        if (!bagGive1.includes("渡しました")) {
          throw new Error(`bag give failed: ${bagGive1}`);
        }
        await waitCount(bot1, "bundle", 1);
        await rcon(`fuguenchant give enchanted_book unbreaking 1 ${BOT1}`);
        await waitCount(bot1, "enchanted_book", 1);
        await rcon(`experience set ${BOT1} 50 levels`);

        // Survival での FuguBag + enchanted_book 不可確認
        const anvilWin = await openStation(bot1, "anvil", "anvil", stationAt);
        try {
          await moveInto(bot1, anvilWin, "bundle", 0);
          await moveInto(bot1, anvilWin, "enchanted_book", 1);
          await ctx.sleep(1_200);
          const result = liveWindow(bot1, anvilWin).slots?.[2];
          if (result && result.name && result.name !== "air") {
            throw new Error(`anvil allowed enchanting FuguBag in survival: result=${result.name}`);
          }
        } finally {
          await closeIfOpen(bot1);
        }

        // Creative ではバニラ上あらゆる本が全アイテムへ付与可能なため、BagProtectListener.onPrepareAnvil が
        // バニラ成立操作も確実に null 化することを検証（name_item パケットは 26.1 bot を切断するため不使用）
        await rcon(`gamemode creative ${BOT1}`);
        await ctx.sleep(300);
        try {
          const creativeAnvil = await openStation(bot1, "anvil", "anvil", stationAt);
          try {
            await moveInto(bot1, creativeAnvil, "bundle", 0);
            await moveInto(bot1, creativeAnvil, "enchanted_book", 1);
            await ctx.sleep(1_200);
            const creativeResult = liveWindow(bot1, creativeAnvil).slots?.[2];
            if (creativeResult && creativeResult.name && creativeResult.name !== "air") {
              throw new Error(
                `anvil allowed enchanting FuguBag in creative: result=${creativeResult.name}`
              );
            }
          } finally {
            await closeIfOpen(bot1);
          }
        } finally {
          await rcon(`gamemode survival ${BOT1}`);
          await clearStation();
        }

        // 空の FuguBag と VANISHING_CURSE Lv2048 剣を改めて配布して預入拒否を確認
        await clearBot(bot1);
        const bagGive2 = await rcon(`bag give ${BOT1} common`);
        if (!bagGive2.includes("渡しました")) {
          throw new Error(`bag give 2 failed: ${bagGive2}`);
        }
        await waitCount(bot1, "bundle", 1);
        const curseGive = await rcon(`fuguenchant give diamond_sword vanishing_curse 2048 ${BOT1}`);
        ctx.note(`vanishing sword -> ${curseGive}`);
        await waitCount(bot1, "diamond_sword", 1);

        await selectServerItem(bot1, "bundle");
        const bagWin = await openByChat(bot1, "/bag", "バックパック");
        try {
          const curBagWin = liveWindow(bot1, bagWin);
          const swordSlot = findBottomSlot(curBagWin, "diamond_sword");
          if (swordSlot < 0) {
            throw new Error("VANISHING_CURSE sword not found in /bag bottom inventory");
          }
          await bot1.clickWindow(swordSlot, 0, 0);
          await ctx.sleep(700);
          const afterWin = liveWindow(bot1, bagWin);
          const topNonEmpty = (afterWin.slots || [])
            .slice(0, 9)
            .filter((s) => s && s.name && s.name !== "air");
          if (topNonEmpty.length > 0) {
            throw new Error(
              `VANISHING_CURSE sword entered FuguBag: ${topNonEmpty.map((s) => s.name).join(",")}`
            );
          }
          if (findBottomSlot(afterWin, "diamond_sword") < 0) {
            throw new Error("VANISHING_CURSE sword disappeared from player inventory in /bag GUI");
          }
        } finally {
          await closeIfOpen(bot1);
        }

        await until(
          "vanishing sword still in bot1 inventory",
          () => countItem(bot1, "diamond_sword") === 1,
          5_000
        );
        await ctx.shot(bot1, "03-bag-curse-blocked");
        return `bag anvil enchant blocked; VANISHING_CURSE Lv2048 deposit rejected & bag stays empty`;
      },
      90_000
    );

    // 4. 2-bot /trade BINDING_CURSE 拒否＆呪い/Lv2048 警告表示確認
    await ctx.step(
      "2-bot /trade BINDING_CURSE 拒否＆呪い/Lv2048 警告表示確認",
      async () => {
        await clearBot(bot1);
        await clearBot(bot2);

        const giveBind = await rcon(`fuguenchant give diamond_sword binding_curse 2048 ${BOT1}`);
        ctx.note(`binding sword -> ${giveBind}`);
        await until("binding sword arrived", () => countItem(bot1, "diamond_sword") === 1, 8_000);
        const bindingInvSlot = bot1.inventory.slots.findIndex(
          (s) => s && s.name === "diamond_sword"
        );
        if (bindingInvSlot < 9) {
          throw new Error(`unexpected binding sword inventory slot: ${bindingInvSlot}`);
        }

        const giveVanish = await rcon(`fuguenchant give diamond_sword vanishing_curse 2048 ${BOT1}`);
        ctx.note(`vanishing sword -> ${giveVanish}`);
        await until("vanishing sword arrived", () => countItem(bot1, "diamond_sword") === 2, 8_000);
        const vanishingInvSlot = bot1.inventory.slots.findIndex(
          (s, idx) => idx !== bindingInvSlot && s && s.name === "diamond_sword"
        );
        if (vanishingInvSlot < 9) {
          throw new Error(`unexpected vanishing sword inventory slot: ${vanishingInvSlot}`);
        }

        await pause(bot1);
        const open1 = waitWindowTitle(bot1, "取引", 15_000);
        const open2 = waitWindowTitle(bot2, "取引", 15_000);
        const invitePromise = ctx.bots
          .waitMessage(
            bot2,
            (line) => /\/trade accept|取引リクエスト/i.test(strip(line)),
            4_000
          )
          .catch(() => "");
        open1.catch(() => {});
        open2.catch(() => {});
        bot1.chat(`/trade ${BOT2}`);

        let bothOpened = false;
        try {
          await Promise.race([
            Promise.all([open1, open2]).then(() => {
              bothOpened = true;
            }),
            invitePromise.then(async (msg) => {
              if (msg && !bothOpened) {
                await pause(bot2);
                bot2.chat(`/trade accept ${BOT1}`);
              }
            }),
          ]);
          if (!bothOpened) {
            await Promise.all([open1, open2]);
          }
        } catch (err) {
          throw new Error(`/trade open failed: ${err.message}`);
        }

        const win1 = await open1;
        const win2 = await open2;
        await ctx.sleep(500);

        const cur1 = liveWindow(bot1, win1);
        const bottomStart = Number.isInteger(cur1.inventoryStart)
          ? cur1.inventoryStart
          : Math.max(0, (cur1.slots || []).length - 36);
        const mappedBindingSlot = bottomStart + (bindingInvSlot - 9);
        const mappedVanishingSlot = bottomStart + (vanishingInvSlot - 9);
        const swordBottomSlots = findBottomSlots(cur1, "diamond_sword");
        const bindingGuiSlot =
          swordBottomSlots.find((idx) => /束縛|binding/i.test(itemBlob(cur1.slots[idx])))
          ?? mappedBindingSlot;
        const vanishingGuiSlot =
          swordBottomSlots.find(
            (idx) => idx !== bindingGuiSlot && /消滅|vanishing/i.test(itemBlob(cur1.slots[idx]))
          )
          ?? (mappedVanishingSlot !== bindingGuiSlot
            ? mappedVanishingSlot
            : swordBottomSlots.find((idx) => idx !== bindingGuiSlot));
        if (bindingGuiSlot == null || vanishingGuiSlot == null || bindingGuiSlot === vanishingGuiSlot) {
          throw new Error(`failed to map trade sword slots: ${swordBottomSlots.join(",")}`);
        }

        // 4a. BINDING_CURSE 剣を Shift クリック → 取引枠に入らず所持枠に残ること
        await bot1.clickWindow(bindingGuiSlot, 0, 1);
        await ctx.sleep(700);
        const afterBindWin = liveWindow(bot1, win1);
        const nonEmptyOwn = TRADE_OWN_SLOTS.filter((slot) => {
          const item = afterBindWin.slots && afterBindWin.slots[slot];
          return item && item.name && item.name !== "air";
        });
        if (nonEmptyOwn.length > 0) {
          throw new Error(`BINDING_CURSE sword entered trade offer slots: ${nonEmptyOwn.join(",")}`);
        }
        if (!afterBindWin.slots[bindingGuiSlot] || afterBindWin.slots[bindingGuiSlot].name !== "diamond_sword") {
          throw new Error(`BINDING_CURSE sword did not stay in bot1 slot ${bindingGuiSlot}`);
        }

        // 4b. VANISHING_CURSE Lv2048 剣を提示 → 相手側スロット & 確認ボタンに呪い警告 + 2048 表示
        await bot1.clickWindow(vanishingGuiSlot, 0, 1);
        await until(
          "VANISHING_CURSE sword reflected on bot2 partner offer",
          () => {
            const w1 = liveWindow(bot1, win1);
            const w2 = liveWindow(bot2, win2);
            return (
              w1.slots?.[0]?.name === "diamond_sword"
              && w2.slots?.[TRADE_PARTNER_FIRST_SLOT]?.name === "diamond_sword"
            );
          },
          8_000
        );
        await ctx.sleep(300);

        const cur2 = liveWindow(bot2, win2);
        const partnerItem = cur2.slots[TRADE_PARTNER_FIRST_SLOT];
        const confirmItem = cur2.slots[TRADE_CONFIRM_SLOT];
        const partnerBlob = itemBlob(partnerItem);
        const confirmBlob = itemBlob(confirmItem);
        ctx.note(`trade partner slot[5] -> ${partnerBlob}`);
        ctx.note(`trade confirm slot[45] -> ${confirmBlob}`);

        if (!/呪い|消滅/.test(partnerBlob) || !partnerBlob.includes("2048")) {
          throw new Error(`partner offer slot missing curse warning or 2048: ${partnerBlob}`);
        }
        if (!/呪い|消滅/.test(confirmBlob)) {
          throw new Error(`confirm button missing curse warning: ${confirmBlob}`);
        }

        // 取引をキャンセルして安全に閉じる
        await bot1.clickWindow(TRADE_CANCEL_SLOT, 0, 0);
        await until(
          "trade windows closed after cancel",
          () => !bot1.currentWindow && !bot2.currentWindow,
          6_000
        ).catch(async () => {
          await closeIfOpen(bot1);
          await closeIfOpen(bot2);
          await pause(bot1);
          bot1.chat("/trade cancel");
        });
        await ctx.shot(bot1, "04-trade-curse-warning");
        return `BINDING_CURSE shift-click blocked; partner+confirm curse/2048 warning verified`;
      },
      90_000
    );

    // 5. DeathKeepGui Lv2048 Lore 保持確認
    await ctx.step(
      "DeathKeepGui Lv2048 Lore 保持確認",
      async () => {
        await clearBot(bot1);
        await rcon(`effect clear ${BOT1}`);
        await rcon(`effect give ${BOT1} minecraft:slow_falling 1000000 0 true`);

        const giveSword = await rcon(`fuguenchant give diamond_sword sharpness 2048 ${BOT1}`);
        ctx.note(`deathkeep sword -> ${giveSword}`);
        await waitCount(bot1, "diamond_sword", 1);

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
        // DeathKeepListener はリスポーン 20tick 後に自動オープンする場合があるため一旦待ってから閉じる
        await ctx.sleep(1_800);
        await closeIfOpen(bot1);

        const dkWin = await openByChat(bot1, "/deathkeep", "死亡品の買い戻し");
        try {
          const curDk = liveWindow(bot1, dkWin);
          let dkSwordSlot = -1;
          for (let i = 0; i < 45 && i < (curDk.slots || []).length; i += 1) {
            if (curDk.slots[i] && curDk.slots[i].name === "diamond_sword") {
              dkSwordSlot = i;
              break;
            }
          }
          if (dkSwordSlot < 0) {
            throw new Error("escrowed diamond_sword not found in /deathkeep GUI");
          }
          const dkBlob = itemBlob(curDk.slots[dkSwordSlot]);
          ctx.note(`deathkeep slot[${dkSwordSlot}] -> ${dkBlob}`);
          if (!dkBlob.includes("2048") || !(/Lv2048|ダメージ増加|sharpness/i.test(dkBlob))) {
            throw new Error(`deathkeep sword lore wiped or missing Lv2048: ${dkBlob}`);
          }
        } finally {
          await closeIfOpen(bot1);
        }
        await ctx.shot(bot1, "05-deathkeep-lore-preserved");
        return `deathkeep escrowed Sharpness Lv2048 lore preserved`;
      },
      90_000
    );

    // 6. 最終エラーログ検証
    await ctx.step(
      "最終エラーログ検証",
      async () => {
        const scan = ctx.log.scanErrors();
        if (scan.fuguOrViaCount > 0) {
          const sample = scan.lines
            .filter((l) => l.fuguOrVia)
            .slice(0, 5)
            .map((l) => l.text)
            .join(" || ");
          throw new Error(`final fugu/via errors=${scan.fuguOrViaCount}: ${sample}`);
        }
        return `fuguOrViaCount=${scan.fuguOrViaCount}`;
      },
      30_000
    );
  } finally {
    for (const bot of [bot1, bot2]) {
      try {
        await closeIfOpen(bot);
      } catch {
        // ignore
      }
    }
    if (bot1) {
      try {
        await pause(bot1);
        bot1.chat("/trade cancel");
        await ctx.sleep(300);
      } catch {
        // ignore
      }
    }
    for (const name of [BOT1, BOT2]) {
      try {
        await rcon(`deop ${name}`);
      } catch (err) {
        ctx.note(`finally deop ${name}: ${err.message}`);
      }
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
