// B-162 モブ・ボス報酬刷新＆バスターズ式「コマバトル」 2-Bot 実機ライブ検証シナリオ
// 1. セットアップ: fugubot1 / fugubot2 接続、サバイバル設定、インベントリ整理、安全平地プラットフォームへ TP
// 2. テスト 1: 専用イカれ装備 2048LV PDC (fugu:crazy_drop_gear / fugu:gacha_prize / fugu:enchant_true_)・Lore・呪い除外検証
// 3. テスト 2: ソロ 3 択ドラフト コマバトル (loot demo pack fast fugubot1 -> /loot 54枠 GUI)
// 4. テスト 3: 2 人マルチ コマバトル衝突・敗者再選択＆慰労ボーナス (loot demo hunt fast fugubot1 fugubot2)
// 5. テスト 4: イカれパック追跡＆全滅ミニコマバトル (loot spawnpack 2 fugubot1)
// 6. テスト 5: RGB モブ複数人撃破→全員確定もりもり＋複数人コマバトル (/rgbmob zombie 1)
// 7. テスト 6: 後片付け＆エラーログゼロ確認 (fuguOrViaCount === 0)

export const budgetMs = 8 * 60 * 1000;

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const COMMAND_GAP_MS = 11_000;

const EXPECTED_PLUGINS = [
  "FuguCore",
  "FuguGacha",
  "FuguEnchantBridge",
  "FuguMobBridge",
];

const SPOTS = [
  [36000, 200, 36000],
  [36500, 200, 36500],
  [37000, 200, 37000],
];

const CHROME_ITEM_NAMES = new Set([
  "air",
  "barrier",
  "iron_bars",
  "glass_pane",
  "white_stained_glass_pane",
  "orange_stained_glass_pane",
  "magenta_stained_glass_pane",
  "light_blue_stained_glass_pane",
  "yellow_stained_glass_pane",
  "lime_stained_glass_pane",
  "pink_stained_glass_pane",
  "gray_stained_glass_pane",
  "light_gray_stained_glass_pane",
  "cyan_stained_glass_pane",
  "purple_stained_glass_pane",
  "blue_stained_glass_pane",
  "brown_stained_glass_pane",
  "green_stained_glass_pane",
  "red_stained_glass_pane",
  "black_stained_glass_pane",
]);

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

function passed(text) {
  return /passed|成功/i.test(strip(text));
}

function missingData(text) {
  return /no element|found no|error|unknown|incorrect|該当なし|見つかりません/i.test(strip(text));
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

function topChestSize(win) {
  if (!win) return 0;
  if (Number.isInteger(win.inventoryStart) && win.inventoryStart > 0) {
    return win.inventoryStart;
  }
  const len = Array.isArray(win.slots) ? win.slots.length : 0;
  return Math.max(0, len - 36);
}

function isTreasureCandidate(slotIndex, item) {
  if (!item || !item.name || CHROME_ITEM_NAMES.has(item.name)) return false;
  if (slotIndex >= 45) return false;
  if (item.name === "player_head") return false;
  const blob = itemBlob(item);
  if (/閉じる|説明|ルール|タイマー|残り時間|ステータス|情報|参加者|確定ボタン|待機中/.test(blob)) {
    return false;
  }
  return true;
}

function findTreasureSlots(win) {
  const topSize = topChestSize(win);
  const slots = (win && win.slots) || [];
  const limit = Math.min(45, topSize || 54, slots.length);
  const preferred = [];
  for (let i = 0; i < limit; i += 1) {
    if (isTreasureCandidate(i, slots[i])) preferred.push(i);
  }
  if (preferred.length > 0) return preferred;
  // フォールバック: 0..topSize-1 から装飾ガラス・バリア以外を抽出
  const fallback = [];
  const fullLimit = Math.min(topSize || 54, slots.length);
  for (let i = 0; i < fullLimit; i += 1) {
    const item = slots[i];
    if (item && item.name && !CHROME_ITEM_NAMES.has(item.name) && item.name !== "player_head") {
      fallback.push(i);
    }
  }
  return fallback;
}

function findConfirmSlot(win) {
  const topSize = topChestSize(win);
  const slots = (win && win.slots) || [];
  const limit = Math.min(topSize || 54, slots.length);
  for (let i = 0; i < limit; i += 1) {
    const item = slots[i];
    if (!item || !item.name || CHROME_ITEM_NAMES.has(item.name)) continue;
    const blob = itemBlob(item);
    if (/確定|決定|confirm/i.test(blob)) return i;
  }
  return -1;
}

function summarizeTopSlots(win) {
  const topSize = topChestSize(win);
  const slots = (win && win.slots) || [];
  const limit = Math.min(topSize || 54, slots.length);
  const out = [];
  for (let i = 0; i < limit; i += 1) {
    const item = slots[i];
    if (!item || !item.name || item.name === "air" || CHROME_ITEM_NAMES.has(item.name)) continue;
    out.push(`${i}:${item.name}`);
  }
  return out.join(",");
}

function parseActiveSessionCount(reply) {
  const s = strip(reply);
  if (!s) return null;
  const m =
    s.match(/activeSessionCount\s*[=:]\s*(\d+)/i)
    || s.match(/アクティブ(?:なコマバトル)?\s*[=:]\s*(\d+)/)
    || s.match(/active\s*[=:]\s*(\d+)/i);
  return m ? Number(m[1]) : null;
}

function isLootStatusIdle(reply) {
  const count = parseActiveSessionCount(reply);
  if (count !== null) return count === 0;
  const s = strip(reply);
  if (!s) return false;
  if (/進行中[^0-9]*0\b/.test(s)) return true;
  if (/進行中.*(?:なし|ありません)|セッションはありません|0\s*件/i.test(s)) return true;
  return false;
}

function hasLootStatusActive(reply) {
  const count = parseActiveSessionCount(reply);
  if (count !== null) return count > 0;
  return !isLootStatusIdle(reply);
}

function vec(bot, x, y, z) {
  const Position = bot.entity.position.constructor;
  return new Position(x, y, z);
}

export async function run(ctx) {
  const lastCmd = new Map();
  const chats = new Map();
  const opHeld = new Set();
  let bot1 = null;
  let bot2 = null;
  let difficulty = "";
  let forceload = null;
  let platform = null;

  async function rcon(cmd) {
    return strip(await ctx.rcon.command(cmd));
  }

  async function setOp(name, enable) {
    if (enable) {
      await rcon(`op ${name}`);
      opHeld.add(name);
    } else {
      await rcon(`deop ${name}`);
      opHeld.delete(name);
    }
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

  async function waitReadyForChat(bot) {
    const at = (lastCmd.get(bot.username) || 0) + COMMAND_GAP_MS;
    const wait = at - Date.now();
    if (wait > 0) await ctx.sleep(wait);
  }

  async function sendChat(bot, text) {
    await waitReadyForChat(bot);
    lastCmd.set(bot.username, Date.now());
    bot.chat(text);
  }

  async function command(bot, text, pred, timeout = 20_000) {
    await waitReadyForChat(bot);
    const heard = pred ? ctx.bots.waitMessage(bot, (line) => pred(strip(line)), timeout) : null;
    lastCmd.set(bot.username, Date.now());
    bot.chat(text);
    return heard ? strip(await heard) : "";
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
      await ctx.sleep(150);
    }
  }

  function waitWindow(bot, ms = 12_000) {
    if (bot.currentWindow) return Promise.resolve(bot.currentWindow);
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        bot.removeListener("windowOpen", onOpen);
        reject(new Error(`${bot.username} windowOpen timeout`));
      }, ms);
      function onOpen(win) {
        clearTimeout(timer);
        resolve(win);
      }
      bot.once("windowOpen", onOpen);
    });
  }

  async function openLootGui(bot, preOpenPromise = null) {
    if (bot.currentWindow && topChestSize(bot.currentWindow) === 54) {
      return bot.currentWindow;
    }
    if (preOpenPromise) {
      const maybe = await Promise.race([preOpenPromise.catch(() => null), ctx.sleep(800).then(() => null)]);
      if (maybe && topChestSize(maybe) === 54) return maybe;
    }
    if (bot.currentWindow && topChestSize(bot.currentWindow) === 54) {
      return bot.currentWindow;
    }
    await waitReadyForChat(bot);
    if (bot.currentWindow && topChestSize(bot.currentWindow) === 54) {
      return bot.currentWindow;
    }
    const pending = waitWindow(bot, 12_000);
    pending.catch(() => {});
    lastCmd.set(bot.username, Date.now());
    bot.chat("/loot");
    const win = await pending;
    await ctx.sleep(300);
    return win;
  }

  async function readLoreForSlot(botName, index, maxLines = 16) {
    const lines = [];
    for (let j = 0; j < maxLines; j += 1) {
      const line = await rcon(
        `data get entity ${botName} Inventory[${index}].components."minecraft:lore"[${j}]`
      );
      if (missingData(line)) break;
      lines.push(line);
    }
    if (lines.length > 0) return lines.join("\n");
    const raw = await rcon(
      `data get entity ${botName} Inventory[${index}].components."minecraft:lore"`
    );
    return missingData(raw) ? "" : raw;
  }

  async function readInventoryEntries(botName) {
    const entries = [];
    for (let i = 0; i < 41; i += 1) {
      const id = await rcon(`data get entity ${botName} Inventory[${i}].id`);
      if (missingData(id)) break;
      const [pdc, crazyGear, gachaPrize, ench, storedEnch, lore] = await Promise.all([
        rcon(`data get entity ${botName} Inventory[${i}].components."minecraft:custom_data".PublicBukkitValues`),
        rcon(`data get entity ${botName} Inventory[${i}].components."minecraft:custom_data".PublicBukkitValues."fugu:crazy_drop_gear"`),
        rcon(`data get entity ${botName} Inventory[${i}].components."minecraft:custom_data".PublicBukkitValues."fugu:gacha_prize"`),
        rcon(`data get entity ${botName} Inventory[${i}].components."minecraft:enchantments"`),
        rcon(`data get entity ${botName} Inventory[${i}].components."minecraft:stored_enchantments"`),
        readLoreForSlot(botName, i, 16),
      ]);
      const combined = [
        `id=${id}`,
        !missingData(pdc) ? `pdc=${pdc}` : "",
        !missingData(crazyGear) ? `crazy_drop_gear=${crazyGear}` : "",
        !missingData(gachaPrize) ? `gacha_prize=${gachaPrize}` : "",
        !missingData(ench) ? `enchantments=${ench}` : "",
        !missingData(storedEnch) ? `stored_enchantments=${storedEnch}` : "",
        lore ? `minecraft:lore=${lore}` : "",
      ].filter(Boolean).join("\n");
      entries.push({
        index: i,
        id,
        pdc: missingData(pdc) ? "" : pdc,
        crazyGear: missingData(crazyGear) ? "" : crazyGear,
        gachaPrize: missingData(gachaPrize) ? "" : gachaPrize,
        ench: missingData(ench) ? "" : ench,
        storedEnch: missingData(storedEnch) ? "" : storedEnch,
        lore,
        combined,
      });
    }
    return { entries, full: entries.map((e) => e.combined).join("\n---\n") };
  }

  async function assertLootIdle(label, timeoutMs = 20_000) {
    const reply = await until(
      `${label} loot status idle`,
      async () => {
        const r = await rcon("loot status");
        return isLootStatusIdle(r) ? r : "";
      },
      timeoutMs
    );
    return reply;
  }

  async function waitLootCompletion(bots, marks, timeoutMs = 35_000) {
    const deadline = Date.now() + timeoutMs;
    const reselected = new Set();
    while (Date.now() < deadline) {
      // 敗者再選択フェーズが開いていれば残り枠をクリック
      for (const b of bots) {
        if (reselected.has(b.username)) continue;
        const win = b.currentWindow;
        if (!win || topChestSize(win) !== 54) continue;
        const slice = chatLines(b).slice(marks.get(b.username) || 0).join(" | ");
        if (/再選択|残り枠|もう1つ|選び直/.test(slice)) {
          const candidates = findTreasureSlots(win);
          if (candidates.length > 0) {
            const pick = candidates[candidates.length - 1];
            reselected.add(b.username);
            ctx.note(`${b.username} reselect click slot=${pick}`);
            b.clickWindow(pick, 0, 0).catch(() => {});
          }
        }
      }

      const status = await rcon("loot status");
      if (isLootStatusIdle(status)) {
        await ctx.sleep(400);
        return status;
      }
      await ctx.sleep(500);
    }
    const lastStatus = await rcon("loot status");
    throw new Error(`loot session did not finish within ${timeoutMs}ms: status=${lastStatus}`);
  }

  async function killNearbyTestMobs(selector, damager1, damager2, openingDamage = 30) {
    for (let round = 0; round < 12; round += 1) {
      const exists = await rcon(`execute at ${BOT1} if entity ${selector}`);
      if (!passed(exists)) return true;
      if (round === 0 && damager2) {
        await rcon(`execute at ${BOT1} run damage ${selector} ${openingDamage} minecraft:player_attack by ${damager1}`);
        await ctx.sleep(700);
        const stillThere = await rcon(`execute at ${BOT1} if entity ${selector}`);
        if (passed(stillThere)) {
          await rcon(`execute at ${BOT1} run damage ${selector} ${openingDamage + 1} minecraft:player_attack by ${damager2}`);
          await ctx.sleep(700);
        }
      }
      const who = round % 2 === 1 && damager2 ? damager2 : damager1;
      await rcon(`execute at ${BOT1} run damage ${selector} 5000 minecraft:player_attack by ${who}`);
      await ctx.sleep(350);
    }
    const remaining = await rcon(`execute at ${BOT1} if entity ${selector}`);
    return !passed(remaining);
  }

  let spot = null;

  try {
    // 1. セットアップ
    await ctx.step(
      "セットアップ＆環境準備",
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

        difficulty = await rcon("difficulty");
        if (/peaceful|ピースフル/i.test(difficulty)) {
          await rcon("difficulty easy");
        }

        bot1 = await ctx.bots.join(BOT1, 90_000);
        bot2 = await ctx.bots.join(BOT2, 90_000);
        bot1.physicsEnabled = false;
        bot2.physicsEnabled = false;
        attachChat(bot1);
        attachChat(bot2);

        for (const name of [BOT1, BOT2]) {
          await setOp(name, false);
          await rcon(`gamemode survival ${name}`);
          await rcon(`clear ${name}`);
          await rcon(`effect clear ${name}`);
          await rcon(`effect give ${name} minecraft:slow_falling 1000000 0 true`);
          await rcon(`effect give ${name} minecraft:resistance 1000000 4 true`);
          await rcon(`effect give ${name} minecraft:regeneration 1000000 2 true`);
          await rcon(`effect give ${name} minecraft:fire_resistance 1000000 0 true`);
        }

        for (const [x, y, z] of SPOTS) {
          await rcon(`execute in minecraft:overworld run forceload add ${x - 24} ${z - 24} ${x + 24} ${z + 24}`);
          forceload = { x1: x - 24, z1: z - 24, x2: x + 24, z2: z + 24 };
          await ctx.sleep(400);
          const checks = await Promise.all([
            rcon(`execute in minecraft:overworld if block ${x} ${y - 1} ${z} minecraft:air`),
            rcon(`execute in minecraft:overworld if block ${x} ${y} ${z} minecraft:air`),
            rcon(`execute in minecraft:overworld if block ${x + 12} ${y} ${z + 12} minecraft:air`),
            rcon(`execute in minecraft:overworld if block ${x - 12} ${y} ${z - 12} minecraft:air`),
          ]);
          if (checks.every(passed)) {
            spot = { x, y, z };
            break;
          }
          await rcon(`execute in minecraft:overworld run forceload remove ${forceload.x1} ${forceload.z1} ${forceload.x2} ${forceload.z2}`);
          forceload = null;
        }
        if (!spot) throw new Error("no clear spot for B-162 test platform");

        platform = { x1: spot.x - 20, y: spot.y - 1, z1: spot.z - 20, x2: spot.x + 20, z2: spot.z + 20 };
        await rcon(
          `execute in minecraft:overworld run fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:stone`
        );
        await rcon(`execute in minecraft:overworld run tp ${BOT1} ${spot.x + 0.5} ${spot.y} ${spot.z + 0.5}`);
        await rcon(`execute in minecraft:overworld run tp ${BOT2} ${spot.x + 2.5} ${spot.y} ${spot.z + 0.5}`);
        await waitPos(bot1, spot.x + 0.5, spot.y, spot.z + 0.5);
        await waitPos(bot2, spot.x + 2.5, spot.y, spot.z + 0.5);
        await rcon(`execute at ${BOT1} run kill @e[type=!player,distance=..80]`);
        return `plugins OK; spot=(${spot.x},${spot.y},${spot.z}); diff=${difficulty}`;
      },
      180_000
    );

    // 2. テスト 1（専用イカれ装備 2048LV PDC・Lore・呪い除外検証）
    await ctx.step(
      "テスト1: 専用イカれ装備 2048LV PDC・Lore・呪い除外検証",
      async () => {
        await clearBot(bot1);
        const rSingle = await rcon(`loot givegear single ${BOT1}`);
        const rHunt = await rcon(`loot givegear hunt_boss ${BOT1} chogath`);
        const rRgb = await rcon(`loot givegear rgb_mythic ${BOT1}`);
        ctx.note(`givegear single=${rSingle} | hunt=${rHunt} | rgb=${rRgb}`);
        for (const [label, reply] of [["single", rSingle], ["hunt_boss", rHunt], ["rgb_mythic", rRgb]]) {
          if (/Unknown|Incorrect|Error|権限|失敗/i.test(reply)) {
            throw new Error(`loot givegear ${label} failed: ${reply}`);
          }
        }

        await until("bot1 receives 3 crazy gears", () => bot1.inventory.items().length >= 3, 10_000);
        const { entries, full } = await readInventoryEntries(BOT1);
        if (entries.length < 3) {
          throw new Error(`expected >=3 server inventory entries, got ${entries.length}: ${full}`);
        }

        let trueLevelCount = 0;
        for (let i = 0; i < entries.length; i += 1) {
          const gear = entries[i];
          const entry = gear.combined;
          ctx.note(`gear[${i}] id=${gear.id} crazy=${gear.crazyGear} prize=${gear.gachaPrize} pdc=${gear.pdc.slice(0, 220)}`);
          if (!gear.crazyGear && !gear.pdc.includes("fugu:crazy_drop_gear")) {
            throw new Error(`gear[${i}] missing fugu:crazy_drop_gear: ${entry}`);
          }
          if (!gear.gachaPrize && !gear.pdc.includes("fugu:gacha_prize")) {
            throw new Error(`gear[${i}] missing fugu:gacha_prize: ${entry}`);
          }
          if (/binding_curse|vanishing_curse/i.test(entry)) {
            throw new Error(`gear[${i}] contains forbidden curse: ${entry}`);
          }
          if (!gear.lore) {
            throw new Error(`gear[${i}] missing minecraft:lore: ${entry}`);
          }
          if (gear.pdc.includes("fugu:enchant_true_")) {
            trueLevelCount += 1;
          }
          const highLvMatches = [...gear.lore.matchAll(/Lv\.?\s*(\d+)/gi)].map((m) => Number(m[1]));
          if (highLvMatches.some((lv) => lv > 255) && !gear.pdc.includes("fugu:enchant_true_")) {
            throw new Error(`gear[${i}] shows Lv>255 in lore without fugu:enchant_true_: ${entry}`);
          }
        }
        if (trueLevelCount < 1) {
          throw new Error(`expected at least 1 gear (rgb_mythic) with fugu:enchant_true_: ${full}`);
        }

        const lastItem = bot1.inventory.items()[bot1.inventory.items().length - 1];
        if (lastItem) {
          await bot1.equip(lastItem, "hand").catch(() => {});
          await ctx.sleep(250);
        }
        await ctx.shot(bot1, "crazy-gear-received");
        return `gears=${entries.length} trueLvItems=${trueLevelCount} curses=0`;
      },
      60_000
    );

    // 3. テスト 2（ソロ 3 択ドラフト コマバトル）
    await ctx.step(
      "テスト2: ソロ 3択ドラフト コマバトル",
      async () => {
        await clearBot(bot1);
        await closeIfOpen(bot1);
        await waitReadyForChat(bot1);

        const chatMark = chatLines(bot1).length;
        const preOpen = waitWindow(bot1, 4_000);
        preOpen.catch(() => {});
        const demoReply = await rcon(`loot demo pack fast ${BOT1}`);
        ctx.note(`demo pack reply=${demoReply}`);
        if (/Unknown|Incorrect|Error|失敗/i.test(demoReply)) {
          throw new Error(`loot demo pack failed: ${demoReply}`);
        }

        const win = await openLootGui(bot1, preOpen);
        const topSize = topChestSize(win);
        if (topSize !== 54) {
          throw new Error(`expected 54-slot koma GUI, got topSize=${topSize} title=${windowTitle(win)}`);
        }
        const topSummary = summarizeTopSlots(win);
        ctx.note(`solo GUI title=${windowTitle(win)} slots=${topSummary}`);
        const candidates = findTreasureSlots(win);
        if (candidates.length === 0) {
          throw new Error(`no treasure slots found in solo 54-slot GUI: ${topSummary}`);
        }

        await ctx.shot(bot1, "solo-draft");
        const pickSlot = candidates[0];
        bot1.clickWindow(pickSlot, 0, 0).catch(() => {});
        await ctx.sleep(600);

        const liveWin = bot1.currentWindow;
        if (liveWin) {
          const confirmSlot = findConfirmSlot(liveWin);
          if (confirmSlot >= 0 && confirmSlot !== pickSlot) {
            bot1.clickWindow(confirmSlot, 0, 0).catch(() => {});
          }
        }

        const statusAfter = await waitLootCompletion([bot1], new Map([[BOT1, chatMark]]), 30_000);
        await closeIfOpen(bot1);
        await until(
          "bot1 solo draft reward in inventory or chat",
          () => {
            const slice = chatLines(bot1).slice(chatMark).join(" | ");
            return bot1.inventory.items().length > 0 || /獲得|受取|報酬|確定|コイン|チケ|証/.test(slice);
          },
          10_000
        );

        const gotItems = bot1.inventory.items().map((i) => `${i.name}x${i.count}`).join(",");
        const chatSlice = chatLines(bot1).slice(chatMark).slice(-4).join(" | ");
        ctx.note(`solo items=[${gotItems}] chat=[${chatSlice}] status=[${statusAfter}]`);
        return `topSize=${topSize} picked=${pickSlot} items=${gotItems || "chat-reward"}`;
      },
      90_000
    );

    // 4. テスト 3（2 人マルチ コマバトル衝突・敗者再選択＆慰労ボーナス）
    await ctx.step(
      "テスト3: 2人マルチ コマバトル衝突・敗者再選択＆慰労",
      async () => {
        await clearBot(bot1);
        await clearBot(bot2);
        await closeIfOpen(bot1);
        await closeIfOpen(bot2);
        await Promise.all([waitReadyForChat(bot1), waitReadyForChat(bot2)]);

        const mark1 = chatLines(bot1).length;
        const mark2 = chatLines(bot2).length;
        const pre1 = waitWindow(bot1, 4_000);
        const pre2 = waitWindow(bot2, 4_000);
        pre1.catch(() => {});
        pre2.catch(() => {});

        const demoReply = await rcon(`loot demo hunt fast ${BOT1} ${BOT2}`);
        ctx.note(`demo hunt reply=${demoReply}`);
        if (/Unknown|Incorrect|Error|失敗/i.test(demoReply)) {
          throw new Error(`loot demo hunt failed: ${demoReply}`);
        }

        const [win1, win2] = await Promise.all([openLootGui(bot1, pre1), openLootGui(bot2, pre2)]);
        if (topChestSize(win1) !== 54 || topChestSize(win2) !== 54) {
          throw new Error(`expected 54-slot GUIs, got ${topChestSize(win1)} / ${topChestSize(win2)}`);
        }
        const candidates1 = findTreasureSlots(win1);
        const candidates2 = findTreasureSlots(win2);
        ctx.note(`multi GUI1=${summarizeTopSlots(win1)} | GUI2=${summarizeTopSlots(win2)}`);
        if (candidates1.length === 0 || candidates2.length === 0) {
          throw new Error(`missing candidates: c1=${candidates1.length} c2=${candidates2.length}`);
        }

        // 意図的に同じ大当たり候補（最初の候補スロット）をクリックして衝突させる
        const collisionSlot = candidates1[0];
        if (!win2.slots[collisionSlot] || CHROME_ITEM_NAMES.has(win2.slots[collisionSlot].name)) {
          throw new Error(`bot2 missing candidate at collisionSlot=${collisionSlot}`);
        }
        bot1.clickWindow(collisionSlot, 0, 0).catch(() => {});
        await ctx.sleep(150);
        bot2.clickWindow(collisionSlot, 0, 0).catch(() => {});
        await ctx.sleep(800);
        await ctx.shot(bot1, "multi-koma-battle");

        const finalStatus = await waitLootCompletion(
          [bot1, bot2],
          new Map([[BOT1, mark1], [BOT2, mark2]]),
          45_000
        );
        await closeIfOpen(bot1);
        await closeIfOpen(bot2);

        const slice1 = chatLines(bot1).slice(mark1).join(" | ");
        const slice2 = chatLines(bot2).slice(mark2).join(" | ");
        const items1 = bot1.inventory.items().map((i) => `${i.name}x${i.count}`).join(",");
        const items2 = bot2.inventory.items().map((i) => `${i.name}x${i.count}`).join(",");
        ctx.note(`multi bot1 items=[${items1}] chat=[${slice1}]`);
        ctx.note(`multi bot2 items=[${items2}] chat=[${slice2}]`);
        ctx.note(`multi status=${finalStatus}`);

        const rewardRe = /獲得|受取|報酬|確定|勝|敗|慰労|コイン|証|チケ/;
        if (!rewardRe.test(slice1) && bot1.inventory.items().length === 0) {
          throw new Error(`bot1 got no reward after multi koma battle: ${slice1}`);
        }
        if (!rewardRe.test(slice2) && bot2.inventory.items().length === 0) {
          throw new Error(`bot2 got no reward after multi koma battle: ${slice2}`);
        }
        const combinedChat = `${slice1} || ${slice2}`;
        if (!/慰労|コイン|証/.test(combinedChat)) {
          throw new Error(`expected consolation (慰労/コイン/証) in multi collision chat: ${combinedChat}`);
        }
        return `collisionSlot=${collisionSlot} b1=[${items1}] b2=[${items2}] status=${finalStatus}`;
      },
      120_000
    );

    // 5. テスト 4（イカれパック追跡＆全滅ミニコマバトル）
    await ctx.step(
      "テスト4: イカれパック追跡＆全滅ミニコマバトル",
      async () => {
        await clearBot(bot1);
        await clearBot(bot2);
        await closeIfOpen(bot1);
        await closeIfOpen(bot2);
        await rcon(`execute at ${BOT1} run kill @e[type=!player,distance=..80]`);
        await waitReadyForChat(bot1);

        const mark1 = chatLines(bot1).length;
        const mark2 = chatLines(bot2).length;
        const spawnReply = await rcon(`loot spawnpack 2 ${BOT1}`);
        ctx.note(`spawnpack reply=${spawnReply}`);
        if (/Unknown|Incorrect|Error|失敗/i.test(spawnReply)) {
          throw new Error(`loot spawnpack failed: ${spawnReply}`);
        }
        await ctx.sleep(800);

        const crazySelector = "@e[tag=fugu_crazy_mob,distance=..64,limit=1,sort=nearest]";
        const spawnedCheck = await rcon(`execute at ${BOT1} if entity ${crazySelector}`);
        if (!passed(spawnedCheck)) {
          throw new Error(`no fugu_crazy_mob found near ${BOT1} after loot spawnpack 2`);
        }

        const cleared = await killNearbyTestMobs(crazySelector, BOT1, BOT2);
        if (!cleared) {
          throw new Error("failed to defeat spawned pack crazy mobs");
        }

        await until(
          "pack wipe mini koma battle notice",
          () => {
            const joined = `${chatLines(bot1).slice(mark1).join(" | ")} || ${chatLines(bot2).slice(mark2).join(" | ")}`;
            return /コマバトル|\/loot|全滅|お宝/.test(joined) ? joined : "";
          },
          15_000
        );
        await ctx.shot(bot1, "pack-wipe-koma");

        const bot2Invited = /コマバトル|\/loot/.test(chatLines(bot2).slice(mark2).join(" | "));
        const win = await openLootGui(bot1);
        if (topChestSize(win) !== 54) {
          throw new Error(`pack mini koma GUI topSize=${topChestSize(win)}`);
        }
        const candidates = findTreasureSlots(win);
        if (candidates.length === 0) {
          throw new Error(`no treasure slots in pack mini koma GUI: ${summarizeTopSlots(win)}`);
        }
        bot1.clickWindow(candidates[0], 0, 0).catch(() => {});
        if (bot2Invited || bot2.currentWindow) {
          const win2 = await openLootGui(bot2);
          if (topChestSize(win2) === 54) {
            const c2 = findTreasureSlots(win2);
            if (c2.length > 0) bot2.clickWindow(c2[c2.length > 1 ? 1 : 0], 0, 0).catch(() => {});
          }
        }

        const statusAfter = await waitLootCompletion(
          [bot1, bot2],
          new Map([[BOT1, mark1], [BOT2, mark2]]),
          35_000
        );
        await closeIfOpen(bot1);
        await closeIfOpen(bot2);
        return `pack wiped & mini koma completed; status=${statusAfter}`;
      },
      120_000
    );

    // 6. テスト 5（RGB モブ複数人撃破→全員確定もりもり＋コマバトル）
    await ctx.step(
      "テスト5: RGBモブ複数人撃破→全員確定もりもり＋コマバトル",
      async () => {
        await clearBot(bot1);
        await clearBot(bot2);
        await closeIfOpen(bot1);
        await closeIfOpen(bot2);
        await rcon(`execute at ${BOT1} run kill @e[type=!player,distance=..80]`);

        const logMark = ctx.log.length();
        const mark1 = chatLines(bot1).length;
        const mark2 = chatLines(bot2).length;

        await setOp(BOT1, true);
        try {
          const spawnMsg = await command(
            bot1,
            "/rgbmob zombie 1",
            (t) => t.includes("RGBモブを召喚") || t.includes("権限"),
            20_000
          );
          ctx.note(`/rgbmob -> ${spawnMsg}`);
          if (!spawnMsg.includes("RGBモブを召喚")) {
            throw new Error(`/rgbmob failed: ${spawnMsg}`);
          }
        } finally {
          await setOp(BOT1, false);
        }

        await ctx.sleep(600);
        const rgbSelector = "@e[type=minecraft:zombie,tag=fugu_rainbow_mob,distance=..48,limit=1,sort=nearest]";
        const rgbExists = await rcon(`execute at ${BOT1} if entity ${rgbSelector}`);
        if (!passed(rgbExists)) {
          throw new Error("RGB zombie not found after /rgbmob zombie 1");
        }
        // テスト安定化のため NoAI 固定
        await rcon(`execute at ${BOT1} run data merge entity ${rgbSelector} {NoAI:1b}`);

        // 気配通知ログ / チャット確認
        const logSlice = ctx.log.textSince(logMark);
        const chatJoined = `${chatLines(bot1).slice(mark1).join(" | ")} || ${chatLines(bot2).slice(mark2).join(" | ")}`;
        ctx.note(`rgb presence chat=[${chatJoined}] logHasRgb=${/RGB|レインボー|気配|rainbow/i.test(logSlice)}`);
        if (!/RGB|レインボー|気配|虹|rainbow/i.test(`${chatJoined}\n${logSlice}`)) {
          throw new Error("missing RGB mob presence notification in chat/log");
        }

        // 実最大 HP を確認し、保護 IV 軽減下でも両ボットが確実に 1% 超貢献できるよう初撃ダメージを決定
        const hpAttr = await rcon(`execute at ${BOT1} run attribute ${rgbSelector} minecraft:max_health get`);
        const hpNums = String(hpAttr).match(/-?\d+(?:\.\d+)?/g);
        const rgbMaxHp = hpNums ? Number(hpNums[hpNums.length - 1]) : NaN;
        const rgbOpeningDmg = Number.isFinite(rgbMaxHp)
          ? Math.max(6, Math.round(rgbMaxHp * 0.3))
          : 6;
        ctx.note(`rgb maxHealth=${rgbMaxHp} openingDamage=${rgbOpeningDmg} (${hpAttr})`);

        // 両ボットでダメージを与えて討伐
        const defeated = await killNearbyTestMobs(rgbSelector, BOT1, BOT2, rgbOpeningDmg);
        if (!defeated) {
          throw new Error("failed to defeat RGB zombie");
        }

        // 両者に確定もりもりチケ配布確認
        await until(
          "both bots receive morimori ticket",
          async () => {
            const c1 = chatLines(bot1).slice(mark1).join(" | ");
            const c2 = chatLines(bot2).slice(mark2).join(" | ");
            let ok1 = c1.includes("かんたもりもり");
            let ok2 = c2.includes("かんたもりもり");
            if (!ok1) {
              const inv1 = await readInventoryEntries(BOT1);
              ok1 = /かんたもりもり|morimori/i.test(inv1.full);
            }
            if (!ok2) {
              const inv2 = await readInventoryEntries(BOT2);
              ok2 = /かんたもりもり|morimori/i.test(inv2.full);
            }
            return ok1 && ok2;
          },
          15_000
        );

        // 複数人 RGB コマバトル発動＆完了確認
        await until(
          "RGB koma battle active or invited",
          async () => {
            const st = await rcon("loot status");
            const c = `${chatLines(bot1).slice(mark1).join(" | ")} || ${chatLines(bot2).slice(mark2).join(" | ")}`;
            return hasLootStatusActive(st) || /コマバトル|\/loot/.test(c);
          },
          12_000
        );

        await Promise.all([waitReadyForChat(bot1), waitReadyForChat(bot2)]);
        const [win1, win2] = await Promise.all([openLootGui(bot1), openLootGui(bot2)]);
        if (topChestSize(win1) !== 54 || topChestSize(win2) !== 54) {
          throw new Error(`RGB koma GUI topSize=${topChestSize(win1)} / ${topChestSize(win2)}`);
        }
        const c1 = findTreasureSlots(win1);
        const c2 = findTreasureSlots(win2);
        if (c1.length === 0 || c2.length === 0) {
          throw new Error(`RGB koma missing candidates: ${c1.length} / ${c2.length}`);
        }
        bot1.clickWindow(c1[0], 0, 0).catch(() => {});
        bot2.clickWindow(c2[c2.length > 1 ? 1 : 0], 0, 0).catch(() => {});
        await ctx.sleep(600);
        await ctx.shot(bot1, "rgb-koma-battle");

        const finalStatus = await waitLootCompletion(
          [bot1, bot2],
          new Map([[BOT1, mark1], [BOT2, mark2]]),
          45_000
        );
        await closeIfOpen(bot1);
        await closeIfOpen(bot2);
        return `both morimori OK; RGB koma completed (${finalStatus})`;
      },
      150_000
    );

    // 7. テスト 6（後片付け＆エラーログゼロ確認）
    await ctx.step(
      "テスト6: 後片付け＆エラーログゼロ確認",
      async () => {
        await closeIfOpen(bot1);
        await closeIfOpen(bot2);
        await rcon(`execute at ${BOT1} run kill @e[type=!player,distance=..100]`);
        await rcon("kill @e[tag=fugu_crazy_mob]");
        await rcon("kill @e[tag=fugu_rainbow_mob]");
        const status = await assertLootIdle("final", 15_000);

        const scan = ctx.log.scanErrors();
        if (scan.fuguOrViaCount > 0) {
          const sample = scan.lines.filter((l) => l.fuguOrVia).slice(0, 5).map((l) => l.text).join(" || ");
          throw new Error(`final fugu/via errors=${scan.fuguOrViaCount}: ${sample}`);
        }
        return `cleanup OK; status=${status}; fuguOrViaCount=0`;
      },
      45_000
    );
  } finally {
    for (const name of [...opHeld, BOT1, BOT2]) {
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
    try {
      await rcon("kill @e[tag=fugu_crazy_mob]");
      await rcon("kill @e[tag=fugu_rainbow_mob]");
      if (spot) {
        await rcon(`execute in minecraft:overworld positioned ${spot.x} ${spot.y} ${spot.z} run kill @e[type=!player,distance=..100]`);
      }
      if (platform) {
        await rcon(
          `execute in minecraft:overworld run fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:air`
        );
      }
      if (forceload) {
        await rcon(`execute in minecraft:overworld run forceload remove ${forceload.x1} ${forceload.z1} ${forceload.x2} ${forceload.z2}`);
      }
    } catch (err) {
      ctx.note(`finally world cleanup failed: ${err.message}`);
    }
    if (/peaceful|ピースフル/i.test(difficulty)) {
      try {
        await rcon("difficulty peaceful");
      } catch (err) {
        ctx.note(`finally restore difficulty: ${err.message}`);
      }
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
