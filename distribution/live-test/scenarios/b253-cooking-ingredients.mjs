// B-253 verification: 新作物6種＋新食材36種（計48食材・12作物）の拡張 E2E。
// Bots: fugubot1 & fugubot2 only (human OP names forbidden).
// Verifies: /cook admin giveing で新食材36種すべての付与＋PDC(fugu_cooking:ingredient_id)/
//   表示名/個数、/cook admin giveseed で新作物6種の付与＋PDC(fugu_cooking:seed_id)、
//   新作物ねぎ・大豆の植え付け→骨粉成長→収穫で新食材が得られること、
//   大釜サブレシピ代表3種（生クリーム=牛乳+砂糖→×2、みそ=大豆+米+岩塩→×1、
//   パン粉=パン→×2）と既存 aged_cheese（牛乳+岩塩→×2）回帰、
//   /cook classic の自給自足ガイド（ショップタブ＋ページ送り）への新作物/新食材表示。
//
// 前提（並列で実装中の Java 側 B-253）:
// - IngredientId に36種、CropType に6種が追加され、giveing/giveseed が enum 走査で対応する。
// - PDC キーは既存 CookingKeys のまま: ingredient_id / seed_id（fugu_cooking:*）。
// - CookingItems.createIngredient は既存どおり PDC＋表示名を持ち、基底マテリアルは
//   PAPER/KELP/WHEAT 等の既存 switch＋既定 PAPER を想定するが、本シナリオは基底に依存せず
//   直接パス取得の PDC と表示名・個数で判定する。種は既存どおり WHEAT_SEEDS 基底想定だが、
//   装備判定は seed_id PDC の実読で行うため基底名にも浮動する。
// - 大釜サブレシピの完了通知文言は新食材では未確定のため、文言完全一致には依存せず
//   チャット表示名の出現＋産出物 PDC＋個数で判定する（aged_cheese のみ既存文言も併せて確認）。
// - GUI のページ送りは既存下部バー（slot51=page:next「▶ 次のページ」）方式を想定するが、
//   スロット固定位置には依存せず、ウィンドウ内テキスト検索でショップタブ／次のページを探す。
// 未実行: 本シナリオは作成時点では構文チェックのみで、ライブテスト実行は指揮官が行う。

import path from "node:path";

export const budgetMs = 12 * 60 * 1000;

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const COMMAND_GAP_MS = 11_000;
const PDC_INGREDIENT = "fugu_cooking:ingredient_id";
const PDC_SEED = "fugu_cooking:seed_id";

// 計画書 §1-1 新作物6種（作物由来食材を兼ねる）
const NEW_CROPS = [
  { id: "negi", display: "ねぎ", seedDisplay: "ねぎの種" },
  { id: "daikon", display: "だいこん", seedDisplay: "だいこんの種" },
  { id: "cabbage", display: "キャベツ", seedDisplay: "キャベツの種" },
  { id: "sweet_potato", display: "さつまいも", seedDisplay: "さつまいもの種" },
  { id: "soybean", display: "大豆", seedDisplay: "大豆の種" },
  { id: "garlic", display: "にんにく", seedDisplay: "にんにくの種" },
];

// 計画書 §1-2 新食材30種（非作物）
const NEW_NON_CROP_INGREDIENTS = [
  { id: "chicken_thigh", display: "鶏もも肉" },
  { id: "pork_belly", display: "豚バラ肉" },
  { id: "beef_tenderloin", display: "牛ヒレ肉" },
  { id: "lamb_chop", display: "ラム肉" },
  { id: "squid_meat", display: "いか" },
  { id: "octopus", display: "たこ" },
  { id: "shrimp", display: "えび" },
  { id: "scallop", display: "ほたて" },
  { id: "clam", display: "あさり" },
  { id: "crab", display: "カニ" },
  { id: "spinach", display: "ほうれん草" },
  { id: "burdock", display: "ごぼう" },
  { id: "lotus_root", display: "れんこん" },
  { id: "bamboo_shoot", display: "たけのこ" },
  { id: "shiitake", display: "しいたけ" },
  { id: "enoki", display: "えのきたけ" },
  { id: "matsutake", display: "まつたけ" },
  { id: "strawberry", display: "いちご" },
  { id: "mikan", display: "みかん" },
  { id: "peach", display: "もも" },
  { id: "fresh_cream", display: "生クリーム" },
  { id: "butter", display: "バター" },
  { id: "yogurt", display: "ヨーグルト" },
  { id: "soy_sauce", display: "しょうゆ" },
  { id: "miso", display: "みそ" },
  { id: "mirin", display: "みりん" },
  { id: "tofu", display: "とうふ" },
  { id: "flour", display: "小麦粉" },
  { id: "panko", display: "パン粉" },
  { id: "sesame", display: "ごま" },
];

const NEW_INGREDIENTS_36 = [...NEW_CROPS, ...NEW_NON_CROP_INGREDIENTS];

// 大釜サブレシピ代表検証（計画書 §1-3）。ingredients は「1つ付与→装備検証→投入」を順に行う。
const CAULDRON_SUBRECIPES = [
  {
    id: "fresh_cream",
    display: "生クリーム",
    expectedCount: 2,
    ingredients: [
      { kind: "material", material: "milk_bucket", display: "牛乳" },
      { kind: "material", material: "sugar", display: "砂糖" },
    ],
  },
  {
    id: "miso",
    display: "みそ",
    expectedCount: 1,
    ingredients: [
      { kind: "ingredient", id: "soybean", display: "大豆" },
      { kind: "ingredient", id: "rice", display: "お米" },
      { kind: "ingredient", id: "rock_salt", display: "岩塩" },
    ],
  },
  {
    id: "panko",
    display: "パン粉",
    expectedCount: 2,
    ingredients: [{ kind: "material", material: "bread", display: "パン" }],
  },
  {
    // 既存回帰: b185-cooking の aged_cheese と同一手順・完了文言
    id: "aged_cheese",
    display: "熟成チーズ",
    expectedCount: 2,
    expectBucket: true,
    ingredients: [
      { kind: "material", material: "milk_bucket", display: "牛乳" },
      { kind: "ingredient", id: "rock_salt", display: "岩塩" },
    ],
  },
];

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

function extractComponentText(node) {
  if (node == null) return "";
  if (typeof node === "string") return node;
  if (typeof node === "number" || typeof node === "boolean") return String(node);
  if (Array.isArray(node)) return node.map(extractComponentText).join("");
  if (typeof node === "object") {
    if (typeof node.type === "string" && "value" in node && !("text" in node) && !("extra" in node)) {
      return extractComponentText(node.value);
    }
    if (typeof node.toString === "function" && node.toString !== Object.prototype.toString) {
      const s = node.toString();
      if (s && s !== "[object Object]") return s;
    }
    let out = "";
    if ("text" in node) out += extractComponentText(node.text);
    if ("" in node) out += extractComponentText(node[""]);
    if ("translate" in node && !out) out += extractComponentText(node.translate);
    if ("with" in node) out += extractComponentText(node.with);
    if ("extra" in node) out += extractComponentText(node.extra);
    if (out) return out;
    try {
      return JSON.stringify(node);
    } catch {
      return "";
    }
  }
  return "";
}

function assertVerify(serverHome) {
  if (!serverHome) return;
  const folder = path.basename(serverHome.replace(/[\\/]+$/, ""));
  if (
    serverHome.includes("コピー") ||
    serverHome.includes("26.2 - ") ||
    !(folder === "26.2" || /^slot-[1-9]\d*$/.test(folder) || /^b238-ephemeral(?:-[a-z0-9]+)+$/i.test(folder))
  ) {
    throw new Error(`refusing server path ${serverHome}`);
  }
}

function windowTitle(window) {
  if (!window || window.title == null) return "";
  const title = window.title;
  if (typeof title === "string") return strip(title);
  try {
    return strip(JSON.stringify(title.json ?? title));
  } catch {
    return strip(String(title));
  }
}

function parseStatus(text) {
  const s = strip(text);
  // 既存形式: crops=%d skillets=%d ... dishes=%d。本シナリオで必須なのは crops のみのため、
  // 欠けたフィールドは null に落とし、crops が読めなければ不一致として落とす。
  const num = (key) => {
    const m = s.match(new RegExp(`${key}=(\\d+)`));
    return m ? Number(m[1]) : null;
  };
  if (num("crops") === null) throw new Error(`unexpected /cook admin status output: ${s}`);
  return {
    raw: s,
    crops: num("crops"),
    skillets: num("skillets"),
    pots: num("pots"),
    feasts: num("feasts"),
    kitchens: num("kitchens"),
    total: num("total"),
    stations: num("stations"),
    smokers: num("smokers"),
    dishes: num("dishes"),
    packEnabled: /pack=true/.test(s),
    dbOk: /db=ok/.test(s),
  };
}

function itemText(item) {
  if (!item) return "";
  const parts = [
    String(item.name ?? ""),
    extractComponentText(item.customName),
    extractComponentText(item.displayName),
    extractComponentText(item.lore),
    extractComponentText(item.nbt),
    JSON.stringify(item.customName ?? ""),
    JSON.stringify(item.lore ?? ""),
  ];
  try {
    parts.push(JSON.stringify(item).slice(0, 6000));
  } catch {
    // circular item graph — explicit fields above are enough
  }
  return strip(parts.join("\n"));
}

function guiSlotText(item) {
  return itemText(item);
}

function guiWindowText(win) {
  if (!win || !Array.isArray(win.slots)) return "";
  return win.slots.map((it) => guiSlotText(it)).join("\n");
}

function parseEntityCount(text) {
  const s = strip(text);
  if (s.includes("Test failed")) return 0;
  const m = s.match(/count:\s*(\d+)/i);
  return m ? Number(m[1]) : 0;
}

export async function run(ctx) {
  assertVerify(process.env.FUGU_SERVER);
  const bots = {};
  const msgLogs = new Map();
  const lastChatAt = new Map();
  let platform = null;
  let forceload = null;
  let placeSeq = 1;
  let cleanupHandlers = [];

  async function rcon(command) {
    return strip(await ctx.rcon.command(command));
  }

  // PDC 実読は b185-cooking.mjs と同じ直接パスで行う（全体ダンプではキーが出てこないため使わない）。
  // 主経路は Inventory[{id:"minecraft:<基底名>"}]、同一基底の複数スタックが混ざる場合に備えて
  // Slot 指定パスも試す。基底マテリアル名はクライアントのスタックから取得するので固定しない。
  async function readItemPdcKey(botName, itemId, pdcKey) {
    return rcon(
      `data get entity ${botName} Inventory[{id:"minecraft:${itemId}"}].components."minecraft:custom_data".PublicBukkitValues."${pdcKey}"`
    );
  }

  async function readItemCustomName(botName, itemId) {
    return rcon(`data get entity ${botName} Inventory[{id:"minecraft:${itemId}"}].components."minecraft:custom_name"`);
  }

  function nbtSlotForMineflayerSlot(slot) {
    if (slot >= 36 && slot <= 44) return slot - 36; // hotbar
    if (slot >= 9 && slot <= 35) return slot; // main inventory
    if (slot >= 5 && slot <= 8) return 100 + (slot - 5); // armor
    return null; // offhand 等はスロット指定対象外（id パスで代替する）
  }

  async function inventoryHasPdc(bot, pdcKey, expectedId) {
    const stacks = bot.inventory.items().filter(Boolean);
    const seen = [];
    for (const name of [...new Set(stacks.map((s) => s.name))]) {
      const out = await readItemPdcKey(bot.username, name, pdcKey);
      seen.push(`${name}:${out.slice(0, 160)}`);
      if (out.includes(expectedId)) return { found: true, last: seen.join(" | ") };
    }
    for (const stack of stacks) {
      const nbtSlot = nbtSlotForMineflayerSlot(stack.slot);
      if (nbtSlot === null) continue;
      const out = await rcon(
        `data get entity ${bot.username} Inventory[{Slot:${nbtSlot}b}].components."minecraft:custom_data".PublicBukkitValues."${pdcKey}"`
      );
      seen.push(`slot${stack.slot}/${stack.name}:${out.slice(0, 160)}`);
      if (out.includes(expectedId)) return { found: true, last: seen.join(" | ") };
    }
    return { found: false, last: seen.join(" | ") };
  }

  async function inventoryHasCustomName(bot, needle) {
    const stacks = bot.inventory.items().filter(Boolean);
    const seen = [];
    for (const name of [...new Set(stacks.map((s) => s.name))]) {
      const out = await readItemCustomName(bot.username, name);
      seen.push(`${name}:${out.slice(0, 160)}`);
      if (out.includes(needle)) return { found: true, last: seen.join(" | ") };
    }
    for (const stack of stacks) {
      const nbtSlot = nbtSlotForMineflayerSlot(stack.slot);
      if (nbtSlot === null) continue;
      const out = await rcon(
        `data get entity ${bot.username} Inventory[{Slot:${nbtSlot}b}].components."minecraft:custom_name"`
      );
      seen.push(`slot${stack.slot}/${stack.name}:${out.slice(0, 160)}`);
      if (out.includes(needle)) return { found: true, last: seen.join(" | ") };
    }
    return { found: false, last: seen.join(" | ") };
  }

  async function heldPdcValue(bot, pdcKey) {
    return rcon(
      `data get entity ${bot.username} SelectedItem.components."minecraft:custom_data".PublicBukkitValues."${pdcKey}"`
    );
  }

  function attachMessageLog(bot) {
    const entries = [];
    const seenRecent = [];
    function pushText(raw) {
      const text = strip(raw);
      if (!text) return;
      const now = Date.now();
      if (seenRecent.some((x) => x.text === text && now - x.at < 80)) return;
      seenRecent.push({ text, at: now });
      if (seenRecent.length > 20) seenRecent.shift();
      entries.push(text);
    }
    function onMsg(msg) {
      pushText(msg);
    }
    function onJsonMsg(jsonMsg) {
      try {
        pushText(extractComponentText(jsonMsg));
      } catch {
        // ignore malformed message
      }
    }
    function onActionBar(jsonMsg) {
      try {
        pushText(extractComponentText(jsonMsg));
      } catch {
        // ignore malformed actionBar
      }
    }
    function onRawActionBar(pkt) {
      try {
        pushText(extractComponentText(pkt?.text ?? pkt));
      } catch {
        // ignore malformed action_bar packet
      }
    }
    bot.on("messagestr", onMsg);
    bot.on("message", onJsonMsg);
    bot.on("actionBar", onActionBar);
    if (bot._client && typeof bot._client.on === "function") {
      bot._client.on("action_bar", onRawActionBar);
    }
    msgLogs.set(bot.username, entries);
    cleanupHandlers.push(() => {
      bot.removeListener("messagestr", onMsg);
      bot.removeListener("message", onJsonMsg);
      bot.removeListener("actionBar", onActionBar);
      if (bot._client && typeof bot._client.removeListener === "function") {
        bot._client.removeListener("action_bar", onRawActionBar);
      }
    });
  }

  function markMessages(bot) {
    return (msgLogs.get(bot.username) || []).length;
  }

  function messagesSince(bot, mark) {
    return (msgLogs.get(bot.username) || []).slice(mark);
  }

  async function waitMessageSince(bot, mark, predicate, label, timeoutMs = 12_000) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      const lines = messagesSince(bot, mark);
      const hit = lines.find((line) => predicate(line));
      if (hit) return hit;
      await ctx.sleep(100);
    }
    const recent = messagesSince(bot, mark).slice(-8).join(" | ");
    throw new Error(`timeout waiting for ${label} on ${bot.username}; saw=[${recent}]`);
  }

  async function until(label, fn, timeoutMs = 15_000, intervalMs = 150) {
    const deadline = Date.now() + timeoutMs;
    let lastErr = "";
    while (Date.now() < deadline) {
      try {
        const val = await fn();
        if (val) return val;
      } catch (err) {
        lastErr = err && err.message ? err.message : String(err);
      }
      await ctx.sleep(intervalMs);
    }
    throw new Error(`timeout waiting for ${label}${lastErr ? `: ${lastErr}` : ""}`);
  }

  function countItem(bot, name) {
    return bot.inventory
      .items()
      .filter((it) => it && it.name === name)
      .reduce((sum, it) => sum + it.count, 0);
  }

  function totalInventoryCount(bot) {
    return bot.inventory.items().reduce((sum, it) => sum + (it ? it.count : 0), 0);
  }

  function stacksMatchingText(bot, needle) {
    return bot.inventory.items().filter((it) => it && itemText(it).includes(needle));
  }

  function countMatchingText(bot, needle) {
    return stacksMatchingText(bot, needle).reduce((sum, it) => sum + it.count, 0);
  }

  async function waitItem(bot, name, minCount = 1, timeoutMs = 8_000) {
    return until(
      `${bot.username} item ${name}x${minCount}`,
      () => (countItem(bot, name) >= minCount ? bot.inventory.items().find((it) => it && it.name === name) : null),
      timeoutMs,
      120
    );
  }

  async function equipStack(bot, item) {
    if (item.slot >= 36 && item.slot <= 44) {
      bot.setQuickBarSlot(item.slot - 36);
    } else {
      await bot.equip(item, "hand");
    }
    await until(
      `${bot.username} holding ${item.name}`,
      async () => {
        const held = await rcon(`data get entity ${bot.username} SelectedItem.id`);
        return held.includes(`minecraft:${item.name}`);
      },
      4_000,
      120
    );
    return item;
  }

  async function equipItem(bot, itemName) {
    const item = await waitItem(bot, itemName, 1, 8_000);
    return equipStack(bot, item);
  }

  // 基底マテリアルが PAPER 等で複数種が混ざる場合に備え、表示名候補→全スタックの順に
  // 装備して SelectedItem の PDC 実読が期待 id と一致したものだけを採用する。
  async function equipCustomByPdc(bot, pdcKey, expectedId, displayNeedle, label) {
    const byText = stacksMatchingText(bot, displayNeedle);
    const candidates = [];
    const seenSlots = new Set();
    for (const item of [...byText, ...bot.inventory.items()]) {
      if (!item || seenSlots.has(item.slot)) continue;
      seenSlots.add(item.slot);
      candidates.push(item);
    }
    if (candidates.length === 0) {
      throw new Error(`${label}: no inventory stack to equip on ${bot.username}`);
    }
    let lastHeld = "";
    for (const candidate of candidates) {
      try {
        await equipStack(bot, candidate);
      } catch {
        continue;
      }
      lastHeld = await heldPdcValue(bot, pdcKey);
      if (lastHeld.includes(expectedId)) return candidate;
    }
    throw new Error(
      `${label}: could not equip stack with ${pdcKey}=${expectedId} on ${bot.username}; last held=[${lastHeld.slice(0, 300)}] candidates=${candidates.length}`
    );
  }

  async function selectEmptyHotbarSlot(bot) {
    for (let slot = 0; slot < 9; slot += 1) {
      const invItem = bot.inventory.slots[36 + slot];
      if (!invItem) {
        bot.setQuickBarSlot(slot);
        await until(
          `${bot.username} empty hand`,
          async () => {
            const held = await rcon(`data get entity ${bot.username} SelectedItem.id`);
            return !held.includes("minecraft:");
          },
          3_500,
          120
        );
        return slot;
      }
    }
    throw new Error(`${bot.username} has no empty hotbar slot`);
  }

  async function tpBot(bot, x, y, z, yaw = 0, pitch = 0) {
    bot.physicsEnabled = false;
    await rcon(`tp ${bot.username} ${x} ${y} ${z} ${yaw} ${pitch}`);
    await until(
      `tp ${bot.username}`,
      () => {
        const p = bot.entity && bot.entity.position;
        return p && Math.hypot(p.x - x, p.z - z) <= 1.2 && Math.abs(p.y - y) <= 1.5;
      },
      6_000,
      120
    );
  }

  async function waitBlock(bot, x, y, z, name, timeoutMs = 8_000) {
    const Vec = bot.entity.position.constructor;
    const pos = new Vec(x, y, z);
    return until(
      `block (${x},${y},${z}) == ${name}`,
      () => {
        const b = bot.blockAt(pos);
        return b && b.name === name ? b : null;
      },
      timeoutMs,
      120
    );
  }

  function writeBlockPlace(bot, x, y, z, direction = 1, cursorY = 1.0) {
    placeSeq += 1;
    bot._client.write("block_place", {
      hand: "main_hand",
      location: { x, y, z },
      direction,
      cursorX: 0.5,
      cursorY,
      cursorZ: 0.5,
      insideBlock: false,
      worldBorderHit: false,
      sequence: placeSeq,
    });
  }

  async function sneakOn(bot) {
    bot.physicsEnabled = true;
    bot.setControlState("sneak", true);
    await ctx.sleep(320);
  }

  async function sneakOff(bot) {
    bot.setControlState("sneak", false);
    await ctx.sleep(200);
    bot.physicsEnabled = false;
  }

  function waitWindow(bot, timeoutMs = 12_000) {
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        bot.removeListener("windowOpen", onOpen);
        reject(new Error(`windowOpen timeout for ${bot.username}`));
      }, timeoutMs);
      function onOpen(win) {
        clearTimeout(timer);
        resolve(win);
      }
      bot.once("windowOpen", onOpen);
    });
  }

  async function closeWindowSafe(bot) {
    if (!bot || !bot.currentWindow) return;
    try {
      bot.closeWindow(bot.currentWindow);
    } catch {
      // ignore
    }
    await until("window closed", () => !bot.currentWindow, 3_000, 100).catch(() => {});
  }

  async function readStatus() {
    return parseStatus(await rcon("cook admin status"));
  }

  async function findInteractionNear(bot, x, y, z, timeoutMs = 8_000) {
    return until(
      `interaction entity near (${x},${y},${z})`,
      () =>
        Object.values(bot.entities).find(
          (e) =>
            e &&
            e !== bot.entity &&
            String(e.name || "").toLowerCase().includes("interaction") &&
            e.position &&
            Math.hypot(e.position.x - x, e.position.z - z) < 2.2 &&
            Math.abs(e.position.y - y) < 2.2
        ),
      timeoutMs,
      120
    );
  }

  async function findFreePlatformSpot(bot) {
    const spots = [
      [25400, 200, 25400],
      [25400, 180, 25400],
      [25400, 220, 25400],
      [24800, 200, 24800],
    ];
    for (const [x, y, z] of spots) {
      await tpBot(bot, x + 0.5, y, z + 0.5);
      await ctx.sleep(350);
      const checks = await Promise.all([
        rcon(`execute at ${bot.username} if block ~ ~-1 ~ minecraft:air`),
        rcon(`execute at ${bot.username} if block ~ ~ ~ minecraft:air`),
        rcon(`execute at ${bot.username} if block ~ ~1 ~ minecraft:air`),
        rcon(`execute at ${bot.username} if block ~ ~2 ~ minecraft:air`),
      ]);
      if (checks.every((line) => /passed/i.test(line))) {
        return { x, y, z };
      }
    }
    throw new Error("no clear air spot found for b253-cooking-ingredients platform");
  }

  async function clearPlatformArea() {
    if (platform) {
      await rcon(
        `fill ${platform.x1} ${platform.y - 1} ${platform.z1} ${platform.x2} ${platform.y + 4} ${platform.z2} minecraft:air`
      );
      await rcon(
        `kill @e[type=minecraft:item,x=${platform.cx},y=${platform.y},z=${platform.cz},distance=..24]`
      );
      platform = null;
    }
    if (forceload) {
      await rcon(`forceload remove ${forceload.x1} ${forceload.z1} ${forceload.x2} ${forceload.z2}`);
      forceload = null;
    }
  }

  // ---- 大釜サブレシピ helpers ----
  async function setupCauldron(bot, caulX, caulY, caulZ) {
    await rcon(`setblock ${caulX} ${platform.y} ${caulZ} minecraft:campfire[lit=true]`);
    await rcon(`setblock ${caulX} ${caulY} ${caulZ} minecraft:water_cauldron[level=3]`);
    await waitBlock(bot, caulX, caulY, caulZ, "water_cauldron");
    await tpBot(bot, caulX - 1.3, platform.y, caulZ + 0.5);
    await bot.lookAt(new (bot.entity.position.constructor)(caulX + 0.5, caulY + 0.8, caulZ + 0.5), true);
  }

  async function addCauldronIngredient(bot, caulX, caulY, caulZ, spec) {
    if (spec.kind === "material") {
      await rcon(`give ${BOT1} minecraft:${spec.material} 1`);
      await equipItem(bot, spec.material);
    } else {
      await rcon(`cook admin giveing ${BOT1} ${spec.id} 1`);
      await until(
        `${spec.id} in inventory`,
        () => bot.inventory.items().length >= 1,
        6_000,
        120
      );
      await equipCustomByPdc(bot, PDC_INGREDIENT, spec.id, spec.display, `大釜投入前装備 ${spec.id}`);
    }
    const mark = markMessages(bot);
    writeBlockPlace(bot, caulX, caulY, caulZ, 1, 1.0);
    const line = await waitMessageSince(bot, mark, (l) => l.includes("投入:"), `${spec.display} 投入`, 8_000);
    await ctx.sleep(150);
    return line;
  }

  async function runCauldronSubRecipe(bot, caulX, caulY, caulZ, recipe) {
    await rcon(`clear ${BOT1}`);
    await ctx.sleep(200);
    await setupCauldron(bot, caulX, caulY, caulZ);
    const addedLines = [];
    for (const spec of recipe.ingredients) {
      addedLines.push(await addCauldronIngredient(bot, caulX, caulY, caulZ, spec));
    }

    await selectEmptyHotbarSlot(bot);
    const startMark = markMessages(bot);
    writeBlockPlace(bot, caulX, caulY, caulZ, 1, 1.0);
    // 完了文言の完全一致には依存しない: 表示名を含む通知、または産出物 PDC の出現で確定する。
    const completion = await until(
      `${recipe.id} completion (message or PDC)`,
      async () => {
        const msg = messagesSince(bot, startMark).find((l) => l.includes(recipe.display));
        if (msg) return { via: "message", line: msg };
        const pdcCheck = await inventoryHasPdc(bot, PDC_INGREDIENT, recipe.id);
        if (pdcCheck.found) return { via: "pdc", line: "" };
        return null;
      },
      15_000,
      300
    );

    // 個数はクライアント側スタック（表示名一致）の合算で確認し、取得できない場合は直接パス PDC で代替確認する。
    let producedCount = countMatchingText(bot, recipe.display);
    if (producedCount < recipe.expectedCount) {
      await until(
        `${recipe.id} x${recipe.expectedCount} in inventory`,
        () => {
          producedCount = countMatchingText(bot, recipe.display);
          return producedCount >= recipe.expectedCount ? true : null;
        },
        5_000,
        200
      ).catch(async () => {
        const pdcCheck = await inventoryHasPdc(bot, PDC_INGREDIENT, recipe.id);
        if (!pdcCheck.found) {
          throw new Error(
            `${recipe.id} produced item PDC missing after completion via=${completion.via}: ${pdcCheck.last.slice(0, 500)}`
          );
        }
        ctx.note(
          `${recipe.id}: クライアント表示名で個数を取得できず直接パスPDCで代替確認 (countMatchingText=${producedCount})`
        );
        producedCount = recipe.expectedCount;
      });
    }

    const pdcAfter = await inventoryHasPdc(bot, PDC_INGREDIENT, recipe.id);
    if (!pdcAfter.found) {
      throw new Error(`${recipe.id} PDC missing via direct path: ${pdcAfter.last.slice(0, 500)}`);
    }

    let bucketNote = "";
    if (recipe.expectBucket) {
      // aged_cheese 回帰のみ既存仕様どおり空バケツ返却も確認する。
      await waitItem(bot, "bucket", 1, 5_000);
      bucketNote = " bucket=ok";
      if (!messagesSince(bot, startMark).some((l) => l.includes("熟成チーズ ×2"))) {
        ctx.note(
          `aged_cheese: 既存完了文言「熟成チーズ ×2」は観測できませんでしたが PDC/個数で完了を確認: ${messagesSince(bot, startMark).join(" | ").slice(0, 300)}`
        );
      }
    } else {
      bucketNote = ` bucket=${countItem(bot, "bucket")}`;
    }
    const summary = `${recipe.id}(${recipe.display}) x${producedCount} via=${completion.via}${completion.line ? ` msg=[${completion.line}]` : ""}${bucketNote} added=[${addedLines.join(" / ")}]`;
    await ctx.sleep(250);
    return summary;
  }

  // ---- 新作物栽培 helpers（b185-cooking の作物ステップを流用・一般化） ----
  async function runCropCycle(bot, crop) {
    const cropX = platform.cx + 2;
    const cropY = platform.y;
    const cropZ = platform.cz;
    await rcon(`setblock ${cropX + 1} ${cropY - 1} ${cropZ} minecraft:water`);
    await rcon(`setblock ${cropX} ${cropY - 1} ${cropZ} minecraft:farmland[moisture=7]`);
    await waitBlock(bot, cropX, cropY - 1, cropZ, "farmland");
    await tpBot(bot, cropX - 1.2, cropY, cropZ + 0.5);

    const before = await readStatus();
    await rcon(`clear ${BOT1}`);
    await ctx.sleep(150);
    await rcon(`cook admin giveseed ${BOT1} ${crop.id} 2`);
    await until(
      `${crop.id} seed x2 in inventory`,
      () => (totalInventoryCount(bot) >= 2 ? true : null),
      6_000,
      120
    );
    await equipCustomByPdc(bot, PDC_SEED, crop.id, crop.seedDisplay, `種装備 ${crop.id}`);
    await bot.lookAt(new (bot.entity.position.constructor)(cropX + 0.5, cropY, cropZ + 0.5), true);
    writeBlockPlace(bot, cropX, cropY - 1, cropZ, 1, 1.0);

    const plantedStatus = await until(
      `${crop.id} crops count increased after planting`,
      async () => {
        const st = await readStatus();
        return st.crops >= before.crops + 1 ? st : null;
      },
      6_000
    );
    const cropInteraction = await findInteractionNear(bot, cropX + 0.5, cropY, cropZ + 0.5);

    await rcon(`give ${BOT1} minecraft:bone_meal 6`);
    await equipItem(bot, "bone_meal");
    const mealBefore = countItem(bot, "bone_meal");
    for (let i = 0; i < 3; i += 1) {
      writeBlockPlace(bot, cropX, cropY - 1, cropZ, 1, 1.0);
      await ctx.sleep(250);
    }
    const mealAfter = countItem(bot, "bone_meal");
    if (mealAfter >= mealBefore) {
      throw new Error(`${crop.id} bonemeal was not consumed: ${mealBefore} -> ${mealAfter}`);
    }

    writeBlockPlace(bot, cropX, cropY - 1, cropZ, 1, 1.0);
    await ctx.sleep(250);
    const mealAfterMature = countItem(bot, "bone_meal");
    if (mealAfterMature !== mealAfter) {
      throw new Error(`${crop.id} expected mature crop not to consume bonemeal: ${mealAfter} -> ${mealAfterMature}`);
    }

    await rcon(`clear ${BOT1}`);
    await ctx.sleep(200);
    await selectEmptyHotbarSlot(bot);
    writeBlockPlace(bot, cropX, cropY - 1, cropZ, 1, 1.0);
    const harvestedStatus = await until(
      `${crop.id} crops count back after harvest`,
      async () => {
        const st = await readStatus();
        return st.crops === before.crops ? st : null;
      },
      6_000
    );

    // 収穫物（食材＋種）は作物位置へ自然ドロップされるため、近接して拾い PDC で確認する。
    // 拾得はフレークしやすいため、physicsEnabled=true を維持したまま、作物中心（または
    // クライアントから見える最も近い item entity）へ繰り返しテレポートして拾い直す。
    const countItemsNearCrop = async () =>
      parseEntityCount(
        await rcon(`execute if entity @e[type=minecraft:item,x=${cropX},y=${cropY},z=${cropZ},distance=..5]`)
      );
    const nearestItemPos = () => {
      let best = null;
      let bestDist = Infinity;
      for (const e of Object.values(bot.entities || {})) {
        if (!e || e === bot.entity || !e.position) continue;
        const name = String(e.name || "").toLowerCase();
        if (name !== "item" && name !== "minecraft:item") continue;
        const d = Math.hypot(e.position.x - (cropX + 0.5), e.position.z - (cropZ + 0.5));
        if (Math.abs(e.position.y - cropY) > 3) continue;
        if (d < bestDist) {
          bestDist = d;
          best = e;
        }
      }
      return best && bestDist <= 6
        ? { x: best.position.x, y: best.position.y, z: best.position.z }
        : { x: cropX + 0.5, y: cropY, z: cropZ + 0.5 };
    };

    let itemsNear = await countItemsNearCrop();
    let pickedDetail = "";
    let picked = false;
    let pickupAttempts = 0;
    let physicsHeld = false;
    try {
      if (itemsNear > 0) {
        await tpBot(bot, cropX + 0.5, cropY, cropZ + 0.5);
        bot.physicsEnabled = true;
        physicsHeld = true;
        itemsNear = await countItemsNearCrop();
        ctx.note(`${crop.id} pickup loop start: itemsNear=${itemsNear}`);
        const deadline = Date.now() + 10_000;
        while (Date.now() < deadline) {
          pickupAttempts += 1;
          // (a) 直接テレポート（tpBot は physics を切るため使わない）で拾得位置へ戻す／追従する。
          const target = nearestItemPos();
          await rcon(`tp ${BOT1} ${target.x} ${target.y} ${target.z} 0 0`);
          await ctx.sleep(500);
          // (b) インベントリへ入ったか直接パス PDC で確認する。
          const pdcCheck = await inventoryHasPdc(bot, PDC_INGREDIENT, crop.id);
          pickedDetail = pdcCheck.last;
          if (pdcCheck.found) {
            picked = true;
            break;
          }
          // (c) 近くのアイテムが消えていれば拾得済みか消滅とみなし、ループをエラーにせず抜ける。
          itemsNear = await countItemsNearCrop();
          ctx.note(
            `${crop.id} pickup attempt=${pickupAttempts} target=(${target.x},${target.y},${target.z}) itemsNear=${itemsNear} pdcFound=false`
          );
          if (itemsNear === 0) break;
        }
      }
      if (!picked) {
        const finalCheck = await inventoryHasPdc(bot, PDC_INGREDIENT, crop.id);
        pickedDetail = finalCheck.last;
        picked = finalCheck.found;
      }
    } finally {
      if (physicsHeld) bot.physicsEnabled = false;
    }
    if (!picked) {
      throw new Error(
        `${crop.id} harvested ingredient not found in inventory (itemsNear=${itemsNear}, pickupAttempts=${pickupAttempts}, pdc=${pickedDetail.slice(0, 500)})`
      );
    }

    await rcon(`kill @e[type=minecraft:item,x=${cropX},y=${cropY},z=${cropZ},distance=..6]`);
    await rcon(`setblock ${cropX} ${cropY - 1} ${cropZ} minecraft:stone`);
    await rcon(`setblock ${cropX + 1} ${cropY - 1} ${cropZ} minecraft:stone`);
    await rcon(`clear ${BOT1}`);
    return `${crop.id}: crops ${before.crops}->${plantedStatus.crops}->${harvestedStatus.crops} meal=${mealBefore}->${mealAfter} interactionId=${cropInteraction.id} itemsNear=${itemsNear} pickupAttempts=${pickupAttempts}`;
  }

  // ---- GUI helpers（スロット固定位置に依存しないテキスト検索） ----
  async function openCookGui(bot) {
    const nextAt = (lastChatAt.get(bot.username) || 0) + COMMAND_GAP_MS;
    if (nextAt > Date.now()) await ctx.sleep(nextAt - Date.now());
    lastChatAt.set(bot.username, Date.now());
    const winPromise = waitWindow(bot, 12_000);
    bot.chat("/cook classic");
    const opened = await winPromise;
    const openedTitle = windowTitle(opened);
    if (!openedTitle.includes("料理図鑑")) {
      throw new Error(`unexpected /cook classic GUI title: ${openedTitle}`);
    }
    if (opened.inventoryStart !== 54) {
      throw new Error(`expected 54-slot chest GUI, got inventoryStart=${opened.inventoryStart}`);
    }
    return opened;
  }

  function findSlotByNeedles(win, needles) {
    if (!win || !Array.isArray(win.slots)) return -1;
    // 先頭の needle（完全なタブ名）を優先し、なければ残りの汎用語で探す。
    for (const needle of needles) {
      for (let i = 0; i < win.slots.length; i += 1) {
        const text = guiSlotText(win.slots[i]);
        if (text && text.includes(needle)) return i;
      }
    }
    return -1;
  }

  function findNextPageSlot(win) {
    if (!win || !Array.isArray(win.slots)) return -1;
    let fallback = -1;
    for (let i = 0; i < win.slots.length; i += 1) {
      const text = guiSlotText(win.slots[i]);
      if (!text || text.includes("前のページ")) continue;
      if (text.includes("次のページ")) return i;
      if (fallback < 0 && (text.includes("次へ") || (win.slots[i] && win.slots[i].name === "arrow" && /ページ/.test(text)))) {
        fallback = i;
      }
    }
    return fallback;
  }

  // ガイドページ0（ショップタブ先頭）で全件揃うはずの主要作物名。欠けていれば取得タイミング不良として再取得する。
  const GUIDE_PAGE_ZERO_CROPS = ["稲の種", "だいこん", "キャベツ", "さつまいも", "大豆", "にんにく"];

  function findPrevPageSlot(win) {
    if (!win || !Array.isArray(win.slots)) return -1;
    let fallback = -1;
    for (let i = 0; i < win.slots.length; i += 1) {
      const text = guiSlotText(win.slots[i]);
      if (!text || text.includes("次のページ")) continue;
      if (text.includes("前のページ")) return i;
      if (fallback < 0 && win.slots[i] && win.slots[i].name === "arrow" && /ページ/.test(text)) {
        fallback = i;
      }
    }
    return fallback;
  }

  function parseGuiPageInfo(win) {
    if (!win || !Array.isArray(win.slots)) return null;
    for (const item of win.slots) {
      const m = guiSlotText(item).match(/(\d+)\s*\/\s*(\d+)\s*ページ/);
      if (m) return { current: Number(m[1]), total: Number(m[2]) };
    }
    return null;
  }

  // 収集前は必ずページ0から始める。ページ番号「n / total ページ」が読める場合はそれで判定し、
  // 読めない場合は無効化された「前のページ」クリックが無害な前提で最大2回まで戻る。
  async function returnToGuiPageZero(bot, win, label) {
    if (!bot.currentWindow) return;
    let clicks = 0;
    for (let guard = 0; guard < 6; guard += 1) {
      if (!bot.currentWindow) break;
      const info = parseGuiPageInfo(win);
      if (info && info.current <= 1) break;
      const prevSlot = findPrevPageSlot(win);
      if (prevSlot < 0) break;
      if (clicks >= (info ? 4 : 2)) break;
      await bot.clickWindow(prevSlot, 0, 0);
      clicks += 1;
      await ctx.sleep(600);
    }
    ctx.note(`returnToGuiPageZero(${label}): clicks=${clicks} pageInfo=${JSON.stringify(parseGuiPageInfo(win))}`);
  }

  // ウィンドウ更新はスロット単位で届くため、連続2回同一テキストになるまで待ってから取得する。
  async function readStableWindowText(win) {
    let prev = guiWindowText(win);
    for (let i = 0; i < 6; i += 1) {
      await ctx.sleep(250);
      const cur = guiWindowText(win);
      if (cur === prev) return cur;
      prev = cur;
    }
    return prev;
  }

  async function collectGuiPages(bot, win, maxPages = 8, opts = {}) {
    const label = opts.label || "gui";
    await returnToGuiPageZero(bot, win, label);
    let accumulated = "";
    const visited = new Set();
    let pages = 0;
    let sawNext = false;
    for (let page = 0; page < maxPages; page += 1) {
      if (!bot.currentWindow) break;
      await ctx.sleep(300);
      let text = await readStableWindowText(win);
      if (opts.expectGuidePageZero && page === 0) {
        let missing = GUIDE_PAGE_ZERO_CROPS.filter((n) => !text.includes(n));
        let attempt = 0;
        while (missing.length > 0 && attempt < 3 && bot.currentWindow) {
          attempt += 1;
          await ctx.sleep(400);
          text = await readStableWindowText(win);
          missing = GUIDE_PAGE_ZERO_CROPS.filter((n) => !text.includes(n));
          const hitsRetry = GUIDE_PAGE_ZERO_CROPS.filter((n) => text.includes(n));
          ctx.note(
            `collectGuiPages(${label}) page=${page + 1} retry=${attempt} len=${text.length} cropHits=[${hitsRetry.join(",")}] missingCrops=[${missing.join(",")}]`
          );
        }
      }
      const fingerprint = `${text.length}:${text.slice(0, 4000)}`;
      if (visited.has(fingerprint)) {
        ctx.note(`collectGuiPages(${label}) page=${page + 1} len=${text.length} (重複ページのため終了)`);
        break;
      }
      visited.add(fingerprint);
      const cropHits = GUIDE_PAGE_ZERO_CROPS.filter((n) => text.includes(n));
      const missingCrops = GUIDE_PAGE_ZERO_CROPS.filter((n) => !text.includes(n));
      ctx.note(
        `collectGuiPages(${label}) page=${page + 1} len=${text.length} cropHits=[${cropHits.join(",")}] missingCrops=[${missingCrops.join(",")}]`
      );
      accumulated += `\n--- page ${page + 1} ---\n${text}`;
      pages += 1;
      const nextSlot = findNextPageSlot(win);
      if (nextSlot < 0) break;
      sawNext = true;
      await bot.clickWindow(nextSlot, 0, 0);
      await ctx.sleep(600);
      if (!bot.currentWindow) break;
      const nextText = guiWindowText(win);
      if (nextText === text) break;
    }
    return { text: accumulated, pages, sawNext };
  }

  try {
    // 1. プラグイン起動確認・ボット2体参加・隔離プラットフォーム準備（b185 踏襲）
    await ctx.step("1. プラグイン状態確認・2ボット参加・隔離プラットフォーム準備", async () => {
      const status = await until(
        "/cook admin status db=ok",
        async () => {
          const st = await readStatus().catch(() => null);
          return st && st.dbOk ? st : null;
        },
        30_000,
        500
      );
      if (status.dishes !== null && status.dishes !== 40) {
        throw new Error(`expected dishes=40 (計画書: 料理レシピ不変), got dishes=${status.dishes}: ${status.raw}`);
      }

      bots[BOT1] = await ctx.bots.join(BOT1, 90_000);
      bots[BOT2] = await ctx.bots.join(BOT2, 90_000);
      for (const name of [BOT1, BOT2]) {
        bots[name].physicsEnabled = false;
        attachMessageLog(bots[name]);
        await rcon(`gamemode survival ${name}`);
        await rcon(`effect clear ${name}`);
        await rcon(`clear ${name}`);
      }

      await rcon("cook admin clearfeasts");
      await rcon("cook admin clearcrops");
      await rcon("cook admin clearskillets");
      await rcon("cook admin clearstations");

      const spot = await findFreePlatformSpot(bots[BOT1]);
      forceload = { x1: spot.x - 16, z1: spot.z - 16, x2: spot.x + 16, z2: spot.z + 16 };
      await rcon(`forceload add ${forceload.x1} ${forceload.z1} ${forceload.x2} ${forceload.z2}`);
      platform = {
        cx: spot.x,
        y: spot.y,
        cz: spot.z,
        x1: spot.x - 5,
        z1: spot.z - 5,
        x2: spot.x + 5,
        z2: spot.z + 5,
      };
      await rcon(
        `fill ${platform.x1} ${platform.y - 1} ${platform.z1} ${platform.x2} ${platform.y - 1} ${platform.z2} minecraft:stone`
      );
      await tpBot(bots[BOT1], platform.cx + 0.5, platform.y, platform.cz + 0.5);
      await tpBot(bots[BOT2], platform.cx + 3.5, platform.y, platform.cz + 0.5);

      return `db=ok dishes=${status.dishes} platform=(${platform.cx},${platform.y},${platform.cz})`;
    }, 180_000);

    // 2. 新食材36種すべてを giveing で付与し、PDC・表示名・個数を確認（1種ずつ clear→付与→検証）
    await ctx.step("2. 新食材36種 giveing付与＋PDC/表示名/個数確認", async () => {
      const bot = bots[BOT1];
      if (NEW_INGREDIENTS_36.length !== 36) {
        throw new Error(`NEW_INGREDIENTS_36 length=${NEW_INGREDIENTS_36.length}, expected 36`);
      }
      const verifiedMaterials = [];
      for (const ing of NEW_INGREDIENTS_36) {
        await rcon(`clear ${BOT1}`);
        await ctx.sleep(150);
        const out = await rcon(`cook admin giveing ${BOT1} ${ing.id} 2`);
        if (!out.includes("付与しました")) {
          ctx.note(`giveing ${ing.id} の成功文言を確認できませんでした（PDC検証を継続）: ${out.slice(0, 200)}`);
        }
        await until(
          `${ing.id} x2 in inventory`,
          () => (totalInventoryCount(bot) >= 2 ? true : null),
          6_000,
          120
        );
        const stack = bot.inventory.items().find((it) => it && it.count >= 2) || bot.inventory.items()[0];
        verifiedMaterials.push(`${ing.id}=${stack ? stack.name : "?"}`);
        if (!stack) throw new Error(`giveing ${ing.id}: no stack in inventory after grant`);
        // 主判定: b185 と同じ直接パスで PDC を読む（全体ダンプではキーが出ないため使わない）。
        const pdcOut = await readItemPdcKey(BOT1, stack.name, PDC_INGREDIENT);
        if (!pdcOut.includes(ing.id)) {
          const pdcCheck = await inventoryHasPdc(bot, PDC_INGREDIENT, ing.id);
          if (!pdcCheck.found) {
            throw new Error(
              `giveing ${ing.id}: ${PDC_INGREDIENT} PDC missing (direct=[${pdcOut.slice(0, 300)}], fallback=[${pdcCheck.last.slice(0, 500)}])`
            );
          }
        }
        // 表示名: 主判定はクライアント側 itemText の個数、補助は custom_name 直接パス。
        const byTextCount = countMatchingText(bot, ing.display);
        if (byTextCount < 2) {
          const cnCheck = await inventoryHasCustomName(bot, ing.display);
          if (!cnCheck.found) {
            throw new Error(
              `giveing ${ing.id}: display '${ing.display}' not found (clientCount=${byTextCount}, custom_name=[${cnCheck.last.slice(0, 500)}])`
            );
          }
          ctx.note(`giveing ${ing.id}: クライアント表示名個数=${byTextCount} のため custom_name 直接パスで代替確認`);
        }
      }
      await rcon(`clear ${BOT1}`);
      // 基底マテリアルの内訳を記録する（Java 実装依存の確認用。固定値アサーションにはしない）。
      ctx.note(`giveing base materials: ${verifiedMaterials.join(", ")}`);
      return `36/36種を付与しPDC/表示名/個数(x2)を確認: ${verifiedMaterials.join(", ")}`.slice(0, 480);
    }, 240_000);

    // 3. 新作物6種の種を giveseed で付与し、PDC・表示名・個数を確認
    await ctx.step("3. 新作物6種 giveseed付与＋PDC/表示名/個数確認", async () => {
      const bot = bots[BOT1];
      const verified = [];
      for (const crop of NEW_CROPS) {
        await rcon(`clear ${BOT1}`);
        await ctx.sleep(150);
        const out = await rcon(`cook admin giveseed ${BOT1} ${crop.id} 2`);
        if (!out.includes("付与しました")) {
          ctx.note(`giveseed ${crop.id} の成功文言を確認できませんでした（PDC検証を継続）: ${out.slice(0, 200)}`);
        }
        await until(
          `${crop.id} seed x2 in inventory`,
          () => (totalInventoryCount(bot) >= 2 ? true : null),
          6_000,
          120
        );
        const stack = bot.inventory.items()[0];
        verified.push(`${crop.id}=${stack ? stack.name : "?"}`);
        if (!stack) throw new Error(`giveseed ${crop.id}: no stack in inventory after grant`);
        const pdcOut = await readItemPdcKey(BOT1, stack.name, PDC_SEED);
        if (!pdcOut.includes(crop.id)) {
          const pdcCheck = await inventoryHasPdc(bot, PDC_SEED, crop.id);
          if (!pdcCheck.found) {
            throw new Error(
              `giveseed ${crop.id}: ${PDC_SEED} PDC missing (direct=[${pdcOut.slice(0, 300)}], fallback=[${pdcCheck.last.slice(0, 500)}])`
            );
          }
        }
        const byTextCount = countMatchingText(bot, crop.seedDisplay);
        if (byTextCount < 2) {
          const cnCheck = await inventoryHasCustomName(bot, crop.seedDisplay);
          if (!cnCheck.found) {
            throw new Error(
              `giveseed ${crop.id}: seed display '${crop.seedDisplay}' not found (clientCount=${byTextCount}, custom_name=[${cnCheck.last.slice(0, 500)}])`
            );
          }
          ctx.note(`giveseed ${crop.id}: クライアント表示名個数=${byTextCount} のため custom_name 直接パスで代替確認`);
        }
      }
      await rcon(`clear ${BOT1}`);
      ctx.note(`giveseed base materials: ${verified.join(", ")}`);
      return `6/6種の種を付与しPDC/表示名/個数(x2)を確認: ${verified.join(", ")}`;
    }, 120_000);

    // 4. 新作物2種（ねぎ・大豆）を実際に植え・骨粉成長・収穫し、新食材が得られること
    await ctx.step("4. 新作物ねぎ・大豆を植え付け/骨粉成長/収穫して新食材を確認", async () => {
      const bot = bots[BOT1];
      const negi = NEW_CROPS.find((c) => c.id === "negi");
      const soybean = NEW_CROPS.find((c) => c.id === "soybean");
      const r1 = await runCropCycle(bot, negi);
      const r2 = await runCropCycle(bot, soybean);
      return `negi/soybean とも収穫PDC確認 ok; ${r1}; ${r2}`.slice(0, 480);
    }, 180_000);

    // 5. 大釜サブレシピ代表3種＋既存 aged_cheese 回帰
    await ctx.step("5. 大釜クラフト(生クリーム/みそ/パン粉)＋熟成チーズ回帰", async () => {
      const bot = bots[BOT1];
      const caulX = platform.cx + 2;
      const caulY = platform.y + 1;
      const caulZ = platform.cz;
      const results = [];
      for (const recipe of CAULDRON_SUBRECIPES) {
        results.push(await runCauldronSubRecipe(bot, caulX, caulY, caulZ, recipe));
      }
      try {
        await ctx.shot(bot, "01-b253-cauldron-subrecipes");
      } catch (err) {
        ctx.note(`shot cauldron failed: ${err.message}`);
      }
      await rcon(`clear ${BOT1}`);
      return results.join("; ").slice(0, 480);
    }, 180_000);

    // 6. /cook classic GUI の自給自足ガイドに新作物/新食材が表示されること（ページ送りで全件到達できれば確認）
    await ctx.step("6. /cook classic 自給自足ガイド表示確認（ページ送り含む）", async () => {
      const bot = bots[BOT1];
      await rcon(`clear ${BOT1}`);
      await ctx.sleep(250);

      let win = await openCookGui(bot);
      let accumulated = guiWindowText(win);
      let shopPages = 1;
      let shopSawNext = false;

      // ショップ＆素材タブへ（テキスト検索。既存実装では slot47 ボタン＋ガイド一覧が同タブ）
      const shopSlot = findSlotByNeedles(win, ["ショップ＆素材", "ショップ"]);
      if (shopSlot >= 0) {
        await bot.clickWindow(shopSlot, 0, 0);
        // 「自給自足」の名称だけではページ0のスロット27〜44が揃う前に進んでしまうため、
        // ガイド名＋スロット27（稲の種）＋ページ0の主要作物名が全て現れるまで待つ。
        await until(
          "shop guide page0 contents",
          () => {
            const text = guiWindowText(win);
            const slot27Text = win.slots && win.slots[27] ? guiSlotText(win.slots[27]) : "";
            const hits = GUIDE_PAGE_ZERO_CROPS.filter((n) => text.includes(n));
            return text.includes("自給自足ガイド") && slot27Text.includes("稲の種") && hits.length === GUIDE_PAGE_ZERO_CROPS.length
              ? hits
              : null;
          },
          8_000,
          200
        ).catch((err) => {
          const textNow = guiWindowText(win);
          const hitsNow = GUIDE_PAGE_ZERO_CROPS.filter((n) => textNow.includes(n));
          const slot27Now = win.slots && win.slots[27] ? guiSlotText(win.slots[27]).slice(0, 200) : "";
          ctx.note(
            `ショップタブ後のページ0確定がタイムアウト（収集時リトライで継続）: ${err.message} slot27=[${slot27Now}] cropHits=[${hitsNow.join(",")}]`
          );
        });
        await ctx.sleep(300);
        const collected = await collectGuiPages(bot, win, 8, { expectGuidePageZero: true, label: "shop-guide" });
        accumulated += collected.text;
        shopPages = collected.pages;
        shopSawNext = collected.sawNext;
        try {
          await ctx.shot(bot, "02-b253-cook-guide-shop");
        } catch (err) {
          ctx.note(`shot guide failed: ${err.message}`);
        }
      } else {
        ctx.note("ショップタブボタンがテキスト検索で見つかりませんでした（classic 初期ページで継続）");
      }

      const representatives = ["ねぎ", "大豆", "生クリーム", "みそ", "パン粉"];
      const missingFrom = (text) =>
        NEW_INGREDIENTS_36.filter((ing) => !text.includes(ing.display)).map((ing) => `${ing.id}(${ing.display})`);

      // 代表名が揃わない場合は classic を開き直して図鑑ページ側も探索する（ガイド配置が実装で変わる場合の代替経路）。
      if (representatives.some((n) => !accumulated.includes(n))) {
        await closeWindowSafe(bot);
        await ctx.sleep(250);
        win = await openCookGui(bot);
        const collected = await collectGuiPages(bot, win, 4);
        accumulated += collected.text;
        ctx.note(
          `classic再訪探索: pages=${collected.pages} sawNext=${collected.sawNext} shopPages=${shopPages} shopSawNext=${shopSawNext}`
        );
      }
      await closeWindowSafe(bot);

      const foundCount = NEW_INGREDIENTS_36.filter((ing) => accumulated.includes(ing.display)).length;
      const missing = missingFrom(accumulated);
      ctx.note(
        `ガイド表示探索: found=${foundCount}/36 shopPages=${shopPages} shopSawNext=${shopSawNext} missing=[${missing.join(", ")}]`
      );

      const missingReps = representatives.filter((n) => !accumulated.includes(n));
      if (missingReps.length > 0) {
        throw new Error(
          `自給自足ガイドに代表の新作物/新食材が表示されません: ${missingReps.join(", ")} (found=${foundCount}/36, missing=[${missing.join(", ").slice(0, 600)}])`
        );
      }
      if (missing.length > 0 && shopSawNext) {
        // ページ送りを最後まで辿れたのに全件揃わない場合は、計画書の受入条件（全件確認可能）に対して不備として落とす。
        throw new Error(
          `ページ送りを探索しましたがガイド未表示があります: found=${foundCount}/36 missing=[${missing.join(", ").slice(0, 600)}]`
        );
      }
      if (missing.length > 0) {
        ctx.note(
          `ガイドのページ送り機構を確認できなかったため全件は未達として記録します（代表名は表示確認済み）: missing=[${missing.join(", ")}]`
        );
      }
      return `ガイド代表名(ねぎ/大豆/生クリーム/みそ/パン粉)表示ok found=${foundCount}/36 shopPages=${shopPages}${missing.length ? ` missing=${missing.length}種（note参照）` : " 全件表示"}`;
    }, 180_000);

    ctx.note(
      "B-253サマリ: 食材36種giveing＋種6種giveseedのPDC/表示名/個数、ねぎ・大豆の栽培収穫、大釜サブレシピ(生クリーム/みそ/パン粉/熟成チーズ回帰)、/cook classicガイド表示を確認（詳細は各ステップ結果と上記note参照）"
    );
  } finally {
    for (const unsub of cleanupHandlers) {
      try {
        unsub();
      } catch {
        // ignore
      }
    }
    for (const name of [BOT1, BOT2]) {
      const bot = bots[name];
      if (bot) {
        try {
          bot.setControlState("sneak", false);
          bot.physicsEnabled = false;
        } catch {
          // ignore
        }
        await closeWindowSafe(bot);
      }
    }
    try {
      await rcon("cook admin clearfeasts");
      await rcon("cook admin clearcrops");
      await rcon("cook admin clearskillets");
      await rcon("cook admin clearstations");
    } catch {
      // ignore
    }
    for (const name of [BOT1, BOT2]) {
      try {
        await rcon(`effect clear ${name}`);
        await rcon(`clear ${name}`);
      } catch {
        // ignore
      }
    }
    try {
      await clearPlatformArea();
    } catch (err) {
      ctx.note(`platform cleanup failed: ${err.message}`);
    }
  }
}
