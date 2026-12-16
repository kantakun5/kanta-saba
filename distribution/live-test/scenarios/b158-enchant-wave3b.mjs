// B-158 (Wave 3B 2048LV 村人転売封鎖・/fugu claim 個数保持・fugu-combat 槍/かかし整合) 実機ライブ検証シナリオ
// 1. 起動＆対象8プラグイン健全性確認 (fuguOrViaCount === 0)
// 2. BINDING_CURSE Lv2048 闇市売却拒否確認 (Classic GUI /shop sell)
// 3. マルチスタック /fugu claim 個数保持確認 (weapons Tier4 納品 DIAMOND×2 -> 満杯郵便 -> claim で2個保持)
// 4. fugu-combat LUNGE Lv2048 槍＆訓練かかし呪い保護・スナップショット確認
// 5. 最終エラーログ検証 (fuguOrViaCount === 0)

export const budgetMs = 6 * 60 * 1000;

const BOT1 = "fugubot1";
const COMMAND_GAP_MS = 11_000;
const BAR_SLOTS = 9;
const OFFSET_DELIVERY = 7;
const DUMMY_TAG = "fugu_combat_training_dummy";

const EXPECTED_PLUGINS = [
  "FuguCore",
  "FuguEnchantBridge",
  "FuguVillagerBridge",
  "FuguMinionBridge",
  "FuguCombat",
  "FuguBags",
  "FuguPlayerUx",
  "FuguTrade",
];

const SPOTS = [
  [39500, 200, 39500],
  [39500, 160, 39500],
  [40500, 200, 40500],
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

function storageUsedCount(bot) {
  return (bot.inventory.slots || []).slice(9, 45).filter(Boolean).length;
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

export async function run(ctx) {
  const lastCmd = new Map();
  const chats = new Map();
  let bot1 = null;
  let forceload = null;
  let platform = null;
  let spot = null;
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
    await until(
      `${bot.username} clear`,
      async () => {
        if (bot.inventory.items().length === 0) return true;
        await rcon(`clear ${bot.username}`);
        return bot.inventory.items().length === 0;
      },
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

  async function tryPlaceHeldBlock(bot, x, y, z) {
    const block = await until(
      `${bot.username} sees stone at ${x},${y},${z}`,
      () => {
        const b = bot.blockAt(vec(bot, x, y, z));
        return b && b.name !== "air" ? b : null;
      },
      6_000
    );
    await bot.lookAt(block.position.offset(0.5, 1.0, 0.5), true);
    await ctx.sleep(250);
    placeSeq += 1;
    bot._client.write("block_place", {
      hand: "main_hand",
      location: block.position,
      direction: 1,
      cursorX: 0.5,
      cursorY: 1.0,
      cursorZ: 0.5,
      insideBlock: false,
      worldBorderHit: false,
      sequence: placeSeq,
    });
  }

  try {
    // 1. 起動＆対象8プラグイン健全性確認
    await ctx.step(
      "起動＆プラグイン健全性確認",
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

        bot1 = await ctx.bots.join(BOT1, 90_000);
        bot1.physicsEnabled = false;
        attachChat(bot1);

        await rcon(`deop ${BOT1}`);
        await rcon(`gamemode survival ${BOT1}`);
        await rcon(`effect give ${BOT1} minecraft:slow_falling 1000000 0 true`);
        await rcon(`effect give ${BOT1} minecraft:resistance 1000000 4 true`);
        await clearBot(bot1);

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
        if (!spot) throw new Error("no clear spot for B-158 test platform");

        platform = { x1: spot.x - 3, y: spot.y - 1, z1: spot.z - 3, x2: spot.x + 3, z2: spot.z + 3 };
        await rcon(
          `execute in minecraft:overworld run fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:stone`
        );
        await rcon(
          `execute in minecraft:overworld positioned ${spot.x} ${spot.y} ${spot.z} run kill @e[tag=${DUMMY_TAG},distance=..24]`
        );
        await rcon(
          `execute in minecraft:overworld run tp ${BOT1} ${spot.x - 1 + 0.5} ${spot.y} ${spot.z + 0.5}`
        );
        await waitPos(bot1, spot.x - 1 + 0.5, spot.y, spot.z + 0.5);
        return `8 plugins OK; fuguViaErr=${scan.fuguOrViaCount}; spot=(${spot.x},${spot.y},${spot.z})`;
      },
      150_000
    );

    // 2. BINDING_CURSE Lv2048 闇市売却拒否確認（Classic GUI / SELL タブ）
    await ctx.step(
      "BINDING_CURSE Lv2048 闇市売却拒否確認",
      async () => {
        await clearBot(bot1);
        const unlockReply = await rcon(`fuguvillager unlock ${BOT1} blackmarket`);
        ctx.note(`unlock blackmarket -> ${unlockReply}`);
        if (!unlockReply.includes("ザン") && !unlockReply.includes("解放")) {
          throw new Error(`unlock blackmarket failed: ${unlockReply}`);
        }

        const giveBind = await rcon(`fuguenchant give diamond_sword binding_curse 2048 ${BOT1}`);
        ctx.note(`binding_curse sword -> ${giveBind}`);
        await waitCount(bot1, "diamond_sword", 1);

        await selectServerItem(bot1, "diamond_sword");
        const trueBind = await rcon(
          `data get entity ${BOT1} SelectedItem.components."minecraft:custom_data".PublicBukkitValues."fugu:enchant_true_binding_curse"`
        );
        ctx.note(`true binding_curse -> ${trueBind}`);
        if (missingData(trueBind) || !/\b2048\b/.test(trueBind)) {
          throw new Error(`missing fugu:enchant_true_binding_curse=2048: ${trueBind}`);
        }

        const giveBindBook = await rcon(`fuguenchant give enchanted_book binding_curse 2048 ${BOT1}`);
        ctx.note(`binding_curse book -> ${giveBindBook}`);
        await waitCount(bot1, "enchanted_book", 1);

        // Layer 2 first (fresh window, empty cursor): stored BINDING_CURSE enchanted_book reaches TraderSellService.sellPlayerSlot
        let bookRejectMsg = "";
        let bmWin = await openByChat(bot1, "/shop sell", "ザン");
        try {
          const curBm = liveWindow(bot1, bmWin);
          const bookSlot = findBottomSlot(curBm, "enchanted_book");
          ctx.note(`bmWin title=${windowTitle(curBm)} invStart=${curBm.inventoryStart} len=${curBm.slots?.length} bookSlot=${bookSlot}`);
          if (bookSlot < 0) {
            throw new Error("BINDING_CURSE enchanted_book not found in /shop sell bottom inventory");
          }
          const markBook = chatLines(bot1).length;
          await bot1.clickWindow(bookSlot, 0, 0);
          try {
            bookRejectMsg = await until(
              "blackmarket stored BINDING_CURSE book rejection chat",
              () =>
                chatLines(bot1)
                  .slice(markBook)
                  .find((l) => /束縛の呪い|買い取れません|売れません|売却:|売却完了/.test(l)),
              10_000
            );
          } catch (e) {
            const seen = chatLines(bot1).slice(markBook).join(" | ");
            throw new Error(`${e.message}; chatAfterBookClick=[${seen}]`);
          }
          ctx.note(`blackmarket binding book click -> ${bookRejectMsg}`);
          if (/売却:|売却完了/.test(bookRejectMsg) || !bookRejectMsg.includes("束縛の呪い付きアイテムは売却できません")) {
            throw new Error(`expected stored BINDING_CURSE rejection, got: ${bookRejectMsg}`);
          }
          await ctx.sleep(400);
          const afterBookBm = liveWindow(bot1, bmWin);
          if (!afterBookBm.slots?.[bookSlot] || afterBookBm.slots[bookSlot].name !== "enchanted_book") {
            throw new Error(`BINDING_CURSE enchanted_book disappeared from GUI slot ${bookSlot}`);
          }
        } finally {
          await closeIfOpen(bot1);
        }

        // Layer 1 (fresh window): applied BINDING_CURSE sword is blocked by BindingCurseListener + VillagerTradeGuiListener(HIGH, ignoreCancelled=true)
        bmWin = await openByChat(bot1, "/shop sell", "ザン");
        try {
          const curBm = liveWindow(bot1, bmWin);
          const swordSlot = findBottomSlot(curBm, "diamond_sword");
          if (swordSlot < 0) {
            throw new Error("BINDING_CURSE diamond_sword not found in /shop sell bottom inventory");
          }
          const markSword = chatLines(bot1).length;
          await bot1.clickWindow(swordSlot, 0, 0);
          await ctx.sleep(1_200);
          const swordChat = chatLines(bot1).slice(markSword);
          if (swordChat.some((l) => /売却:|売却完了/.test(l))) {
            throw new Error(`applied BINDING_CURSE sword was sold! chat=${swordChat.join(" | ")}`);
          }
          const afterSwordBm = liveWindow(bot1, bmWin);
          if (!afterSwordBm.slots?.[swordSlot] || afterSwordBm.slots[swordSlot].name !== "diamond_sword") {
            throw new Error(`BINDING_CURSE sword disappeared from GUI slot ${swordSlot}`);
          }
        } finally {
          await closeIfOpen(bot1);
        }

        await until(
          "BINDING_CURSE items stay in client inventory",
          () => countItem(bot1, "diamond_sword") === 1 && countItem(bot1, "enchanted_book") === 1,
          5_000
        );
        const serverSlot = await findServerSlot(bot1, "diamond_sword");
        const bookServerSlot = await findServerSlot(bot1, "enchanted_book");
        if (!serverSlot || !bookServerSlot) {
          throw new Error(`BINDING_CURSE item disappeared from server inventory: sword=${Boolean(serverSlot)} book=${Boolean(bookServerSlot)}`);
        }
        await ctx.shot(bot1, "01-blackmarket-binding-blocked");
        return `L1 sword blocked (kept=${serverSlot.kind}.${serverSlot.index}); L2 book rejected (${bookRejectMsg}, kept=${bookServerSlot.kind}.${bookServerSlot.index})`;
      },
      90_000
    );

    // 3. マルチスタック /fugu claim 個数保持確認（weapons Tier4 納品 DIAMOND×2）
    await ctx.step(
      "マルチスタック /fugu claim 個数保持確認",
      async () => {
        await clearBot(bot1);
        const preClaim = await collectCommand(bot1, "/fugu claim", 3_000);
        ctx.note(`pre-claim -> ${preClaim.join(" | ")}`);
        await clearBot(bot1);

        await rcon("fuguvillager restock");
        await rcon(`fuguvillager represet ${BOT1} weapons`);
        const unlockWeapons = await rcon(`fuguvillager unlock ${BOT1} weapons`);
        if (!unlockWeapons.includes("ガルド") && !unlockWeapons.includes("解放")) {
          throw new Error(`unlock weapons failed: ${unlockWeapons}`);
        }
        const repAdded = await rcon(`fuguvillager repadd ${BOT1} weapons 300`);
        ctx.note(`weapons repadd -> ${repAdded}`);

        // 36枠すべてを埋めた状態で weapons Tier4 納品（8 iron + 8 coal 消費後も各8個残り空き枠 0 -> DIAMOND×2 が郵便へ送られる）
        await rcon(`give ${BOT1} minecraft:iron_ingot 16`);
        await rcon(`give ${BOT1} minecraft:coal 16`);
        await rcon(`give ${BOT1} minecraft:wooden_shovel 34`);
        await until("36 storage slots full for delivery", () => storageUsedCount(bot1) === 36, 10_000);

        const hubWin = await openByChat(bot1, "/shop", "トレーダーショップ一覧");
        let weaponsCardSlot = -1;
        for (let i = 0; i < 18; i += 1) {
          const s = hubWin.slots?.[i];
          if (s && s.name === "iron_sword" && itemBlob(s).includes("ガルド")) {
            weaponsCardSlot = i;
            break;
          }
        }
        if (weaponsCardSlot < 0) {
          await closeIfOpen(bot1);
          throw new Error("weapons trader card (ガルド) not found in /shop hub");
        }

        const openWeapons = waitWindowTitle(bot1, "ガルド", 15_000);
        openWeapons.catch(() => {});
        await bot1.clickWindow(weaponsCardSlot, 0, 0);
        const weaponsWin = await openWeapons;
        await ctx.sleep(400);

        try {
          const containerEnd = Number.isInteger(weaponsWin.inventoryStart)
            ? weaponsWin.inventoryStart
            : weaponsWin.slots.length - 36;
          const barBase = containerEnd - BAR_SLOTS;
          const deliverySlot = barBase + OFFSET_DELIVERY;
          const mark = chatLines(bot1).length;
          await bot1.clickWindow(deliverySlot, 0, 0);
          await until(
            "weapons Tier4 delivery completed & mailed",
            () => {
              const recent = chatLines(bot1).slice(mark);
              const done = recent.some((l) => l.includes("納品完了"));
              const mailed = recent.some((l) => l.includes("郵便に送りました: /fugu claim"));
              const failed = recent.find((l) =>
                /納品するアイテムが足りません|納品済み|失敗|受け取れませんでした/.test(l)
              );
              if (failed) throw new Error(`weapons delivery failed: ${failed}`);
              return done && mailed;
            },
            15_000
          );
        } finally {
          await closeIfOpen(bot1);
        }

        const mailboxLines = await collectCommand(bot1, "/fugu mailbox", 3_000);
        const mailboxJoined = mailboxLines.join(" | ");
        ctx.note(`mailbox before claim -> ${mailboxJoined}`);
        if (!mailboxJoined || mailboxJoined.includes("mailbox empty")) {
          throw new Error(`expected mailed DIAMOND x2 in /fugu mailbox, got: ${mailboxJoined}`);
        }
        if (countItem(bot1, "diamond") !== 0) {
          throw new Error("diamond entered full inventory instead of mailbox");
        }

        await clearBot(bot1);
        await until("bot1 cleared before claim", () => storageUsedCount(bot1) === 0, 10_000);

        const claimLines = await collectCommand(bot1, "/fugu claim", 4_000);
        const claimJoined = claimLines.join(" | ");
        ctx.note(`claim output -> ${claimJoined}`);
        if (!claimJoined.includes("claimStatus=CLAIMED") || !claimJoined.includes("受け取りました")) {
          throw new Error(`expected CLAIMED on /fugu claim, got: ${claimJoined}`);
        }
        if (/item_b64[":=]+[A-Za-z0-9+/=]{24,}/.test(claimJoined)) {
          throw new Error(`raw item_b64 dumped in /fugu claim chat: ${claimJoined}`);
        }

        await until("2 claimed diamonds in client inventory", () => countItem(bot1, "diamond") === 2, 10_000);
        await selectServerItem(bot1, "diamond");
        const serverCountReply = await rcon(`data get entity ${BOT1} SelectedItem.count`);
        ctx.note(`claimed diamond server SelectedItem.count -> ${serverCountReply}`);
        if (missingData(serverCountReply) || !/\b2\b/.test(serverCountReply)) {
          throw new Error(`expected claimed diamond count=2 on server (not 1), got: ${serverCountReply}`);
        }

        const afterMailbox = await collectCommand(bot1, "/fugu mailbox", 2_500);
        if (!afterMailbox.join(" | ").includes("mailbox empty")) {
          throw new Error(`mailbox not empty after claim: ${afterMailbox.join(" | ")}`);
        }
        await ctx.shot(bot1, "01b-multistack-claim-ok");
        return `delivery mailed DIAMOND×2; /fugu claim restored count=2 (${serverCountReply})`;
      },
      150_000
    );

    // 4. fugu-combat LUNGE Lv2048 槍＆訓練かかし呪い保護・スナップショット確認
    await ctx.step(
      "fugu-combat LUNGE Lv2048 槍＆訓練かかし呪い保護確認",
      async () => {
        await clearBot(bot1);

        const giveSpear = await rcon(`fuguenchant give diamond_spear lunge 2048 ${BOT1}`);
        ctx.note(`lunge spear -> ${giveSpear}`);
        await waitCount(bot1, "diamond_spear", 1);
        await selectServerItem(bot1, "diamond_spear");
        const trueLunge = await rcon(
          `data get entity ${BOT1} SelectedItem.components."minecraft:custom_data".PublicBukkitValues."fugu:enchant_true_lunge"`
        );
        const spearLore = await readLoreLines(ctx, BOT1, 8);
        ctx.note(`spear true lunge -> ${trueLunge}`);
        ctx.note(`spear lore -> ${spearLore}`);
        if (missingData(trueLunge) || !/\b2048\b/.test(trueLunge)) {
          throw new Error(`diamond_spear missing fugu:enchant_true_lunge=2048: ${trueLunge}`);
        }
        if (!spearLore || !(/2048|突進/.test(spearLore))) {
          throw new Error(`diamond_spear lore missing LUNGE/2048: ${spearLore}`);
        }

        // B-238 fixture: /combat dummy is a paid two-step purchase; fixtures use the
        // RCON admin grant instead (free distribution, fugu.combat.admin console path).
        await rcon("combat admin dummy-backfill-scan");
        // B-238: dummy-backfill-scan walks unloaded chunks asynchronously, so
        // an immediate `combat admin dummy` is fail-closed until the scan
        // completes. Retry the grant for up to 45s (2s arrival wait per try);
        // only an explicit refusal in the sync reply aborts immediately.
        const dummyDeadline = Date.now() + 45_000;
        let dummyGranted = false;
        while (Date.now() < dummyDeadline && !dummyGranted) {
          if (countItem(bot1, "armor_stand") >= 1) {
            dummyGranted = true;
            break;
          }
          const dummyReply = await rcon(`combat admin dummy ${BOT1}`);
          ctx.note(`admin dummy -> ${dummyReply}`);
          // grantAdminDummyIfWithinLimit is async: the sync RCON reply is "" while
          // the ownership count -> main-thread grant is in flight, so only an
          // explicit refusal is an error; await the item arrival itself below.
          if (/できません|失敗|見つかりません|上限|OPのみ/.test(dummyReply)) {
            throw new Error(`admin dummy grant failed: ${dummyReply}`);
          }
          try {
            await waitCount(bot1, "armor_stand", 1, 2_000);
            dummyGranted = true;
          } catch {
            // Scan still in flight (fail-closed, no item): retry the grant.
          }
        }
        if (!dummyGranted) {
          throw new Error("training dummy in inventory timed out after 45s of combat admin dummy retries");
        }
        await selectServerItem(bot1, "armor_stand");
        const dummyPdc = await rcon(
          `data get entity ${BOT1} SelectedItem.components."minecraft:custom_data".PublicBukkitValues."fugucombat:training_dummy_item"`
        );
        const dummyLore = await readLoreLines(ctx, BOT1, 8);
        ctx.note(`dummy pdc -> ${dummyPdc}`);
        ctx.note(`dummy lore -> ${dummyLore}`);
        if (missingData(dummyPdc) || !/:\s*1b\b/.test(dummyPdc)) {
          throw new Error(`training dummy missing fugucombat:training_dummy_item=1b: ${dummyPdc}`);
        }
        if (!dummyLore.includes("fugucombat/training_dummy")) {
          throw new Error(`training dummy lore missing fugucombat/training_dummy insertion: ${dummyLore}`);
        }

        // 通常かかしを設置し、LUNGE Lv2048 槍で攻撃して動作確認＆スクリーンショット撮影
        await tryPlaceHeldBlock(bot1, spot.x + 1, spot.y - 1, spot.z);
        await until(
          "training dummy spawned on platform",
          async () => passed(await rcon(`execute at ${BOT1} if entity @e[tag=${DUMMY_TAG},distance=..12]`)),
          8_000
        );
        await selectServerItem(bot1, "diamond_spear");
        const dummyEntity = await until(
          "bot1 sees dummy entity",
          () =>
            Object.values(bot1.entities || {}).find(
              (e) => e && String(e.name || "").includes("armor_stand")
            ),
          6_000
        );
        // Minecraft 26.2 diamond_spear (PiercingWeapon) requires full attack charge (MINIMUM_ATTACK_CHARGE=1.0, ~21 ticks),
        // reach 2.0..4.5 along server look vector, and ServerboundPlayerActionPacket.Action.STAB (status=7).
        await rcon(
          `execute in minecraft:overworld run tp ${BOT1} ${spot.x - 2 + 0.5} ${spot.y} ${spot.z + 0.5} -90 8`
        );
        await ctx.sleep(1_600);
        let customName = "";
        let lastSeenName = "";
        for (let attempt = 1; attempt <= 3 && !customName; attempt += 1) {
          bot1._client.write("block_dig", {
            status: 7,
            location: { x: 0, y: 0, z: 0 },
            face: 0,
            sequence: 0,
          });
          customName = await until(
            `dummy CustomName reflects spear hit (attempt ${attempt})`,
            async () => {
              const name = await rcon(
                `execute at ${BOT1} run data get entity @e[tag=${DUMMY_TAG},limit=1] CustomName`
              );
              lastSeenName = name;
              return !missingData(name) && /DPS|\d+打/.test(name) ? name : "";
            },
            2_500
          ).catch(() => "");
          if (!customName && attempt < 3) {
            await ctx.sleep(1_500);
          }
        }
        if (!customName) {
          throw new Error(`dummy CustomName did not reflect spear hit; lastCustomName=${lastSeenName}`);
        }
        ctx.note(`dummy CustomName -> ${customName}`);
        await ctx.shot(bot1, "02-combat-spear-dummy");

        // Lunge の移動後に作業位置へ戻し、通常かかしを片付けてからエンチャント付きかかしのスナップショット往復を検証
        await rcon(
          `execute in minecraft:overworld run tp ${BOT1} ${spot.x - 1 + 0.5} ${spot.y} ${spot.z + 0.5} -90 10`
        );
        await ctx.sleep(250);
        await rcon(`execute at ${BOT1} run kill @e[tag=${DUMMY_TAG},distance=..12]`);
        await until(
          "normal dummy removed",
          async () => !passed(await rcon(`execute at ${BOT1} if entity @e[tag=${DUMMY_TAG},distance=..12]`)),
          6_000
        );
        await clearBot(bot1);

        const giveEnchDummy = await rcon(
          `give ${BOT1} minecraft:armor_stand[custom_data={PublicBukkitValues:{"fugucombat:training_dummy_item":1b,"fugu:enchant_true_unbreaking":5}},enchantments={"minecraft:unbreaking":5}] 1`
        );
        if (/Unknown|Error|Expected|Incorrect|Malformed|不明|構文/i.test(giveEnchDummy)) {
          throw new Error(`give enchanted dummy failed: ${giveEnchDummy}`);
        }
        await waitCount(bot1, "armor_stand", 1);
        await selectServerItem(bot1, "armor_stand");

        await tryPlaceHeldBlock(bot1, spot.x + 1, spot.y - 1, spot.z);
        await until(
          "enchanted training dummy spawned",
          async () => passed(await rcon(`execute at ${BOT1} if entity @e[tag=${DUMMY_TAG},distance=..12]`)),
          8_000
        );
        await until(
          "enchanted dummy item consumed on place",
          () => countItem(bot1, "armor_stand") === 0,
          6_000
        );

        const snapshotPdc = await until(
          "dummy entity PDC stores fugucombat:dummy_item_snapshot",
          async () => {
            const specific = await rcon(
              `execute at ${BOT1} run data get entity @e[tag=${DUMMY_TAG},limit=1] BukkitValues."fugucombat:dummy_item_snapshot"`
            );
            if (!missingData(specific) && (/\[B;/.test(specific) || /following entity data/i.test(specific))) {
              return specific;
            }
            const all = await rcon(
              `execute at ${BOT1} run data get entity @e[tag=${DUMMY_TAG},limit=1] BukkitValues`
            );
            return !missingData(all) && all.includes("fugucombat:dummy_item_snapshot") ? all : "";
          },
          6_000
        );
        ctx.note(`enchanted dummy snapshot PDC -> ${snapshotPdc.slice(0, 160)}`);

        const enchDummyEntity = await until(
          "bot1 sees enchanted dummy entity",
          () =>
            Object.values(bot1.entities || {}).find(
              (e) =>
                e &&
                String(e.name || "").includes("armor_stand") &&
                e.position &&
                e.position.distanceTo(bot1.entity.position) < 8
            ),
          6_000
        );

        const pickupMark = chatLines(bot1).length;
        let pickupMsg = "";
        bot1.setControlState("sneak", true);
        await ctx.sleep(350);
        try {
          for (let attempt = 1; attempt <= 3 && !pickupMsg; attempt += 1) {
            await bot1.lookAt(enchDummyEntity.position.offset(0, 1.0, 0), true);
            await ctx.sleep(100);
            bot1._client.write("use_entity", {
              target: enchDummyEntity.id,
              hand: "main_hand",
              location: { x: 0, y: 0.5, z: 0 },
              sneaking: true,
            });
            pickupMsg = await until(
              `enchanted dummy pickup attempt ${attempt}`,
              async () => {
                const gone = !passed(
                  await rcon(`execute at ${BOT1} if entity @e[tag=${DUMMY_TAG},distance=..12]`)
                );
                const msg = chatLines(bot1)
                  .slice(pickupMark)
                  .find((l) => l.includes("訓練かかしを回収しました"));
                return gone && msg ? msg : "";
              },
              2_500
            ).catch(() => "");
          }
        } finally {
          bot1.setControlState("sneak", false);
        }
        if (!pickupMsg) {
          throw new Error(
            `sneak-right-click pickup did not recover enchanted dummy: chat=${chatLines(bot1).slice(pickupMark).join(" | ")}`
          );
        }
        ctx.note(`enchanted dummy pickup -> ${pickupMsg}`);

        await waitCount(bot1, "armor_stand", 1);
        await selectServerItem(bot1, "armor_stand");
        const restoredTrueUnbreaking = await rcon(
          `data get entity ${BOT1} SelectedItem.components."minecraft:custom_data".PublicBukkitValues."fugu:enchant_true_unbreaking"`
        );
        const restoredDummyFlag = await rcon(
          `data get entity ${BOT1} SelectedItem.components."minecraft:custom_data".PublicBukkitValues."fugucombat:training_dummy_item"`
        );
        const restoredVanillaUnbreaking = await rcon(
          `data get entity ${BOT1} SelectedItem.components."minecraft:enchantments"."minecraft:unbreaking"`
        );
        ctx.note(
          `restored dummy -> true_unbreaking=${restoredTrueUnbreaking}; dummy_item=${restoredDummyFlag}; vanilla_unbreaking=${restoredVanillaUnbreaking}`
        );
        if (missingData(restoredTrueUnbreaking) || !/\b5\b/.test(restoredTrueUnbreaking)) {
          throw new Error(
            `restored dummy missing fugu:enchant_true_unbreaking=5: ${restoredTrueUnbreaking}`
          );
        }
        if (missingData(restoredDummyFlag) || !/:\s*1b\b/.test(restoredDummyFlag)) {
          throw new Error(
            `restored dummy missing fugucombat:training_dummy_item=1b: ${restoredDummyFlag}`
          );
        }
        if (missingData(restoredVanillaUnbreaking) || !/\b5\b/.test(restoredVanillaUnbreaking)) {
          throw new Error(
            `restored dummy missing minecraft:unbreaking=5: ${restoredVanillaUnbreaking}`
          );
        }

        // エンチャント付きかかしを片付けてから、呪い付きかかしの設置拒否を検証
        await clearBot(bot1);

        const giveCursedDummy = await rcon(
          `give ${BOT1} minecraft:armor_stand[custom_data={PublicBukkitValues:{"fugucombat:training_dummy_item":1b,"fugu:enchant_true_binding_curse":1}},enchantments={"minecraft:binding_curse":1}] 1`
        );
        if (/Unknown|Error|Expected|Incorrect|Malformed|不明|構文/i.test(giveCursedDummy)) {
          throw new Error(`give cursed dummy failed: ${giveCursedDummy}`);
        }
        await waitCount(bot1, "armor_stand", 1);
        await selectServerItem(bot1, "armor_stand");

        const mark = chatLines(bot1).length;
        await tryPlaceHeldBlock(bot1, spot.x + 1, spot.y - 1, spot.z);

        const blockMsg = await until(
          "cursed dummy rejection chat",
          () =>
            chatLines(bot1)
              .slice(mark)
              .find((l) => l.includes("呪い付きの訓練かかしは設置できません")),
          6_000
        );

        const spawnedCursed = passed(
          await rcon(`execute at ${BOT1} if entity @e[tag=${DUMMY_TAG},distance=..12]`)
        );
        if (spawnedCursed) {
          throw new Error("cursed training dummy was unexpectedly placed");
        }
        if (countItem(bot1, "armor_stand") !== 1) {
          throw new Error("cursed training dummy item vanished after blocked placement");
        }
        ctx.note(`cursed dummy place attempt -> ${blockMsg}`);
        return `diamond_spear lunge=2048; dummy insertion+hit+snapshot roundtrip OK; cursed dummy placement blocked`;
      },
      120_000
    );

    // 5. 最終エラーログ検証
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
    try {
      await closeIfOpen(bot1);
    } catch {
      // ignore
    }
    try {
      await rcon(`deop ${BOT1}`);
    } catch (err) {
      ctx.note(`finally deop ${BOT1}: ${err.message}`);
    }
    try {
      if (forceload) {
        await rcon(`execute in minecraft:overworld run forceload add ${forceload.x} ${forceload.z}`);
        await ctx.sleep(300);
      }
      if (spot) {
        await rcon(
          `execute in minecraft:overworld positioned ${spot.x} ${spot.y} ${spot.z} run kill @e[tag=${DUMMY_TAG},distance=..24]`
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
      ctx.note(`finally block/entity cleanup failed: ${err.message}`);
    }
    try {
      await rcon(`clear ${BOT1}`);
      await rcon(`effect clear ${BOT1}`);
      await rcon(`gamemode survival ${BOT1}`);
    } catch (err) {
      ctx.note(`finally reset ${BOT1}: ${err.message}`);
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
