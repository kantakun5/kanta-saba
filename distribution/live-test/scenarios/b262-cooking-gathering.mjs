// B-262 verification: 料理材料集め導線強化 E2E（食材ガイド・種ショップ・マロンのデイリー食材依頼）。
// Bots: fugubot1 & fugubot2 & fugubot3 only (human OP names forbidden). slot-2 の 2-Bot ライブテスト想定。
// 主ボット（BOT1）は環境変数 FUGU_B262_BOT=fugubot2 または fugubot3 で切り替えられる（既定 fugubot1）。
// BOT2 は同居ボットとして両方 join する（BOT1=fugubot3 のとき BOT2=fugubot2）。
// Verifies:
//   1. /cook admin status (db=ok + daily_request=<id> required=3 rewardCoins=250) と /cook daily 案内、
//      /cook guide 2・3 で既存54枠ガイドの該当ページ/項目が開くこと。
//   2. fuguvillager unlock food 後、/cook shop → 種ショップ導線 → 12種表示 → トマトの種1個購入
//      （残高ちょうど -100C、PDC fugu_cooking:seed_id=tomato の種がインベントリにあること）。
//   3. cook admin giveing で本日の依頼食材3個を付与 → 依頼カードから納品
//      （完了通知・残高 +250C・食材3個消費・おまかせ種1個付与、再クリックで二重納品なし）。
//   4. 回帰: /cook guide 1 の3ページ目構成（ページ表示 1/3・項目）と /cook shop の依頼/種導線表示。
//
// 前提（二重実行・冪等性）:
// - cook admin に resetdaily 相当のコマンドは実装にない（CookingCommand.handleAdmin に該当 case なし）。
//   同一 JST 日に 2 回連続実行する場合は、検証環境（slot-2）の
//   plugins/FuguCooking/cooking.db の daily_request_claims から実行予定ボットの本日分
//   （または本日分全行）をテスト側でクリアすること（サーバー停止中推奨）。本シナリオ側は DB を直接触らない。
//   既に完了済みの場合はステップ1で前提未達として失敗させ、完了扱いにはしない。
// - 同日2回目以降の実行方法（推奨）: 1回目は既定で主ボット fugubot1、2回目は
//   FUGU_B262_BOT=fugubot2、3回目は FUGU_B262_BOT=fugubot3 のように主ボットを切り替えて実行する。
//   Core 側報酬の冪等キーは
//   cook-daily-request-<dayKey>-<playerUuid> のため、別プレイヤー扱いとなり同日でも新規キーで
//   デイリー依頼を検証できる（上記の daily_request_claims クリアと併用すること）。
// - GUI のスロットは固定位置に依存せず、ウィンドウ内テキスト（種ショップ導線の lore、本日のマロン依頼
//   カード名＋食材名＋納品 lore、ページ表示 "n / 3 ページ"、種ボタンの表示名）で探索する。
// - 種/食材の個数は RCON data get のスロット指定 PDC 実読（readItemPdcKey 方式）を主判定とし、
//   クライアント表示名の個数を補助判定として併記する。日替わり食材 id は admin status から動的取得する。

import path from "node:path";

export const budgetMs = 12 * 60 * 1000;

const raw = (process.env.FUGU_B262_BOT || "fugubot1").trim().toLowerCase();
const BOT1 = /^fugubot[123]$/.test(raw) ? raw : "fugubot1";
const BOT2 = BOT1 === "fugubot2" ? "fugubot1" : "fugubot2";
const COMMAND_GAP_MS = 11_000;
const PDC_INGREDIENT = "fugu_cooking:ingredient_id";
const PDC_SEED = "fugu_cooking:seed_id";
const SEED_PRICE_COINS = 100;
const EXPECTED_DAILY_REQUIRED = 3;
const EXPECTED_DAILY_REWARD_COINS = 250;

// CropType 12種の種表示名（CookingGui.drawSeedShopTab の seedShopButton 表示名 "<種名> を購入" で探索する）
const SEED_CROPS = [
  { id: "rice", seedDisplay: "稲の種" },
  { id: "tomato", seedDisplay: "トマトの種" },
  { id: "onion", seedDisplay: "たまねぎの種" },
  { id: "chili", seedDisplay: "唐辛子の種" },
  { id: "tea_leaf", seedDisplay: "茶葉の種" },
  { id: "herb", seedDisplay: "香りハーブの種" },
  { id: "negi", seedDisplay: "ねぎの種" },
  { id: "daikon", seedDisplay: "だいこんの種" },
  { id: "cabbage", seedDisplay: "キャベツの種" },
  { id: "sweet_potato", seedDisplay: "さつまいもの種" },
  { id: "soybean", seedDisplay: "大豆の種" },
  { id: "garlic", seedDisplay: "にんにくの種" },
];
const SEED_IDS = SEED_CROPS.map((c) => c.id);

// IngredientId（非作物36種）の表示名。admin status の daily_request=<id> から動的に引くため網羅する。
const NON_CROP_DISPLAY = {
  wagyu_sirloin: "和牛サーロイン",
  tonkotsu_bacon: "豚骨ベーコン",
  rock_salt: "岩塩",
  dashi_kombu: "だし昆布",
  truffle: "香りトリュフ",
  aged_cheese: "熟成チーズ",
  chicken_thigh: "鶏もも肉",
  pork_belly: "豚バラ肉",
  beef_tenderloin: "牛ヒレ肉",
  lamb_chop: "ラム肉",
  squid_meat: "いか",
  octopus: "たこ",
  shrimp: "えび",
  scallop: "ほたて",
  clam: "あさり",
  crab: "カニ",
  spinach: "ほうれん草",
  burdock: "ごぼう",
  lotus_root: "れんこん",
  bamboo_shoot: "たけのこ",
  shiitake: "しいたけ",
  enoki: "えのきたけ",
  matsutake: "まつたけ",
  strawberry: "いちご",
  mikan: "みかん",
  peach: "もも",
  fresh_cream: "生クリーム",
  butter: "バター",
  yogurt: "ヨーグルト",
  soy_sauce: "しょうゆ",
  miso: "みそ",
  mirin: "みりん",
  tofu: "とうふ",
  flour: "小麦粉",
  panko: "パン粉",
  sesame: "ごま",
};

// 既存ガイド3ページ（18枠×3、表示順は IngredientGuideCatalog.guideEntries）の代表項目。
// ページ2 = entries[18..35]、ページ3 = entries[36..47]、ページ1 = entries[0..17]（作物12＋非作物先頭6）。
const GUIDE_PAGE_REPS = {
  1: ["稲の種", "トマトの種", "にんにくの種", "熟成チーズ"],
  2: ["鶏もも肉", "いか", "ほうれん草", "いちご"],
  3: ["みそ", "生クリーム", "パン粉", "ごま"],
};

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
  const num = (key) => {
    const m = s.match(new RegExp(`${key}=(\\d+)`));
    return m ? Number(m[1]) : null;
  };
  if (num("crops") === null) throw new Error(`unexpected /cook admin status output: ${s}`);
  // B-262 dailyRequestStatusLine: "daily_request=<ingredientId> required=<n> rewardCoins=<n>"
  const daily = s.match(/daily_request=([a-z0-9_]+)\s+required=(\d+)\s+rewardCoins=(\d+)/);
  return {
    raw: s,
    crops: num("crops"),
    dishes: num("dishes"),
    dbOk: /db=ok/.test(s),
    dailyRequestId: daily ? daily[1] : null,
    dailyRequired: daily ? Number(daily[2]) : null,
    dailyRewardCoins: daily ? Number(daily[3]) : null,
  };
}

function parseBalanceMinor(text) {
  const match = strip(text).match(/残高=([0-9,]+(?:\.[0-9]+)?)/);
  if (!match) throw new Error(`no balance in: ${strip(text)}`);
  return Math.round(Number(match[1].replaceAll(",", "")) * 100);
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

function parseGuiPageInfo(win) {
  if (!win || !Array.isArray(win.slots)) return null;
  for (const item of win.slots) {
    const m = guiSlotText(item).match(/(\d+)\s*\/\s*(\d+)\s*ページ/);
    if (m) return { current: Number(m[1]), total: Number(m[2]) };
  }
  return null;
}

export async function run(ctx) {
  assertVerify(process.env.FUGU_SERVER);
  const bots = {};
  const msgLogs = new Map();
  const lastChatAt = new Map();
  let cleanupHandlers = [];

  // ステップ間で共有する本日の依頼情報と残高（ステップ2→3の前後差分検証用）
  let todayIngredientId = null;
  let todayDisplayName = null;
  let dailyRequired = EXPECTED_DAILY_REQUIRED;
  let dailyRewardCoins = EXPECTED_DAILY_REWARD_COINS;
  let balanceAfterSeedMinor = null;

  async function rcon(command) {
    return strip(await ctx.rcon.command(command));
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

  async function chatGap(bot) {
    const nextAt = (lastChatAt.get(bot.username) || 0) + COMMAND_GAP_MS;
    if (nextAt > Date.now()) await ctx.sleep(nextAt - Date.now());
    lastChatAt.set(bot.username, Date.now());
  }

  async function chatCmd(bot, text, predicate, label, timeoutMs = 20_000) {
    await chatGap(bot);
    const mark = markMessages(bot);
    bot.chat(text);
    return waitMessageSince(bot, mark, predicate, label || text, timeoutMs);
  }

  async function getBalanceMinor(bot) {
    const line = await chatCmd(
      bot,
      "/fugu balance",
      (l) => l.includes("残高="),
      `${bot.username} /fugu balance`,
      20_000
    );
    return parseBalanceMinor(line);
  }

  async function waitBalanceMinor(bot, expectedMinor, label) {
    let last = null;
    for (let attempt = 0; attempt < 3; attempt += 1) {
      last = await getBalanceMinor(bot);
      if (last === expectedMinor) return last;
      ctx.note(`${label}: balance attempt=${attempt + 1} got=${last} expected=${expectedMinor}`);
      if (attempt < 2) await ctx.sleep(500);
    }
    throw new Error(`${label}: balance=${last} expected=${expectedMinor}`);
  }

  function countMatchingText(bot, needle) {
    return bot.inventory
      .items()
      .filter((it) => it && itemText(it).includes(needle))
      .reduce((sum, it) => sum + it.count, 0);
  }

  function nbtSlotForMineflayerSlot(slot) {
    if (slot >= 36 && slot <= 44) return slot - 36; // hotbar
    if (slot >= 9 && slot <= 35) return slot; // main inventory
    if (slot >= 5 && slot <= 8) return 100 + (slot - 5); // armor
    return null;
  }

  async function pdcValueForSlot(botName, mineflayerSlot, pdcKey) {
    const nbtSlot = nbtSlotForMineflayerSlot(mineflayerSlot);
    if (nbtSlot === null) return "";
    return rcon(
      `data get entity ${botName} Inventory[{Slot:${nbtSlot}b}].components."minecraft:custom_data".PublicBukkitValues."${pdcKey}"`
    );
  }

  // インベントリ全スタックを1周し、種PDC/食材PDCのスロット指定実読と表示名個数を併記する。
  // 実効個数は「PDC合計>0ならPDC、0なら表示名」のフォールバックで決める（消費後は両方0になる）。
  // スロット毎に RCON が発生するため1周に時間がかかる。until で待つ呼び出し側は 15秒/150ms で待つこと。
  async function snapshotInventory(bot) {
    let seedPdc = 0;
    let tomatoPdc = 0;
    let ingredientPdc = 0;
    const details = [];
    for (const stack of bot.inventory.items().filter(Boolean)) {
      const seedOut = await pdcValueForSlot(bot.username, stack.slot, PDC_SEED);
      const ingOut = todayIngredientId
        ? await pdcValueForSlot(bot.username, stack.slot, PDC_INGREDIENT)
        : "";
      const seedHit = SEED_IDS.find((id) => seedOut.includes(id)) || null;
      if (seedHit) {
        seedPdc += stack.count;
        if (seedHit === "tomato") tomatoPdc += stack.count;
      }
      if (todayIngredientId && ingOut.includes(todayIngredientId)) ingredientPdc += stack.count;
      details.push(
        `${stack.slot}:${stack.name}x${stack.count} seed=[${seedOut.slice(0, 90)}] ing=[${ingOut.slice(0, 90)}]`
      );
    }
    const seedText = SEED_CROPS.reduce((sum, c) => sum + countMatchingText(bot, c.seedDisplay), 0);
    const tomatoText = countMatchingText(bot, "トマトの種");
    const ingredientText = todayDisplayName ? countMatchingText(bot, todayDisplayName) : 0;
    const eff = (pdc, text) => (pdc > 0 ? pdc : text);
    return {
      seedTotal: eff(seedPdc, seedText),
      tomatoSeed: eff(tomatoPdc, tomatoText),
      ingredient: eff(ingredientPdc, ingredientText),
      seedPdc,
      tomatoPdc,
      ingredientPdc,
      seedText,
      tomatoText,
      ingredientText,
      details: details.join(" | ").slice(0, 900),
    };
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

  async function openGuiCommand(bot, commandText) {
    await closeWindowSafe(bot);
    await chatGap(bot);
    const winPromise = waitWindow(bot, 12_000);
    winPromise.catch(() => {});
    bot.chat(commandText);
    const opened = await winPromise;
    const openedTitle = windowTitle(opened);
    if (!openedTitle.includes("料理図鑑")) {
      throw new Error(`unexpected GUI title for ${commandText}: ${openedTitle}`);
    }
    if (opened.inventoryStart !== 54) {
      throw new Error(`expected 54-slot chest GUI for ${commandText}, got inventoryStart=${opened.inventoryStart}`);
    }
    return opened;
  }

  // ウィンドウ更新はスロット単位で届くため、連続2回同一テキストになるまで待ってから取得する（b253 流用）。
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

  function findSlotByNeedles(win, needles) {
    if (!win || !Array.isArray(win.slots)) return -1;
    for (const needle of needles) {
      for (let i = 0; i < win.slots.length; i += 1) {
        const text = guiSlotText(win.slots[i]);
        if (text && text.includes(needle)) return i;
      }
    }
    return -1;
  }

  function findSlotWhere(win, predicate) {
    if (!win || !Array.isArray(win.slots)) return -1;
    for (let i = 0; i < win.slots.length; i += 1) {
      const text = guiSlotText(win.slots[i]);
      if (text && predicate(text)) return i;
    }
    return -1;
  }

  async function waitWindowText(win, needles, label, timeoutMs = 10_000) {
    return until(
      label,
      () => {
        const text = guiWindowText(win);
        return needles.every((n) => text.includes(n)) ? text : null;
      },
      timeoutMs,
      200
    );
  }

  async function expectGuidePage(bot, win, expectedPage) {
    const reps = GUIDE_PAGE_REPS[expectedPage] || [];
    await until(
      `/cook guide ${expectedPage} page=${expectedPage} reps`,
      () => {
        const info = parseGuiPageInfo(win);
        const text = guiWindowText(win);
        const repsHit = reps.filter((n) => text.includes(n));
        return info && info.current === expectedPage && repsHit.length === reps.length ? { info, text } : null;
      },
      10_000,
      250
    ).catch((err) => {
      const text = guiWindowText(win);
      const repsHit = reps.filter((n) => text.includes(n));
      const missing = reps.filter((n) => !text.includes(n));
      throw new Error(
        `${err.message} pageInfo=${JSON.stringify(parseGuiPageInfo(win))} repsHit=[${repsHit.join(",")}] missing=[${missing.join(",")}]`
      );
    });
    const stable = await readStableWindowText(win);
    const info = parseGuiPageInfo(win);
    if (!info || info.current !== expectedPage || info.total !== 3) {
      throw new Error(`/cook guide ${expectedPage}: pageInfo=${JSON.stringify(info)}, expected ${expectedPage}/3`);
    }
    const missing = reps.filter((n) => !stable.includes(n));
    if (missing.length > 0) {
      throw new Error(`/cook guide ${expectedPage}: reps missing after stable read: ${missing.join(", ")}`);
    }
    if (!stable.includes("自給自足ガイド")) {
      throw new Error(`/cook guide ${expectedPage}: 自給自足ガイド header not found`);
    }
    return { text: stable, info };
  }

  async function readStatus() {
    return parseStatus(await rcon("cook admin status"));
  }

  async function collectDailyLines(bot) {
    await chatGap(bot);
    const mark = markMessages(bot);
    bot.chat("/cook daily");
    await waitMessageSince(bot, mark, (l) => l.includes("本日のマロン依頼"), "/cook daily header", 15_000);
    await until(
      "/cook daily lines complete",
      () => {
        const joined = messagesSince(bot, mark).join("\n");
        return joined.includes("報酬:") && joined.includes("入手先:") && joined.includes("状態:") ? joined : null;
      },
      8_000,
      200
    );
    return messagesSince(bot, mark);
  }

  try {
    // 1. プラグイン起動・SQLite確認、本日の依頼（admin status / /cook daily）、/cook guide 2・3
    await ctx.step("1. プラグイン起動・本日の依頼確認・ガイド2/3表示確認", async () => {
      const status = await until(
        "/cook admin status db=ok daily_request",
        async () => {
          const st = await readStatus().catch(() => null);
          return st && st.dbOk && st.dailyRequestId ? st : null;
        },
        30_000,
        500
      );
      if (status.dishes !== null && status.dishes !== 40) {
        throw new Error(`expected dishes=40, got dishes=${status.dishes}: ${status.raw}`);
      }
      todayIngredientId = status.dailyRequestId;
      dailyRequired = status.dailyRequired;
      dailyRewardCoins = status.dailyRewardCoins;
      todayDisplayName = NON_CROP_DISPLAY[todayIngredientId] || null;
      if (!todayDisplayName) {
        throw new Error(`daily_request id not in non-crop map: ${todayIngredientId} (raw=${status.raw})`);
      }
      if (dailyRequired !== EXPECTED_DAILY_REQUIRED || dailyRewardCoins !== EXPECTED_DAILY_REWARD_COINS) {
        throw new Error(
          `daily_request spec mismatch: required=${dailyRequired} rewardCoins=${dailyRewardCoins}, expected ${EXPECTED_DAILY_REQUIRED}/${EXPECTED_DAILY_REWARD_COINS} (raw=${status.raw})`
        );
      }
      ctx.note(
        `admin status: db=ok dishes=${status.dishes} daily_request=${todayIngredientId}(${todayDisplayName}) required=${dailyRequired} rewardCoins=${dailyRewardCoins}`
      );

      ctx.note(`main bot (BOT1)=${BOT1} co-bot (BOT2)=${BOT2} env FUGU_B262_BOT=${process.env.FUGU_B262_BOT || "(unset→fugubot1)"}`);
      bots[BOT1] = await ctx.bots.join(BOT1, 90_000);
      bots[BOT2] = await ctx.bots.join(BOT2, 90_000);
      for (const name of [BOT1, BOT2]) {
        bots[name].physicsEnabled = false;
        attachMessageLog(bots[name]);
        await rcon(`gamemode survival ${name}`);
        await rcon(`effect clear ${name}`);
        await rcon(`clear ${name}`);
      }

      const bot = bots[BOT1];
      const dailyLines = await collectDailyLines(bot);
      const dailyJoined = dailyLines.join("\n");
      const alreadyCompleted = dailyLines.some((l) => l.includes("本日完了") && l.includes("完了済み"));
      if (alreadyCompleted) {
        throw new Error(
          `前提未達: ${BOT1} の本日のマロン依頼は既に完了済みです。同一経路を再検証するには検証環境の plugins/FuguCooking/cooking.db の daily_request_claims から本日分の ${BOT1} 行（または本日分全行）をクリアして再実行してください（cook admin resetdaily は実装にありません）。同日2回目の場合は FUGU_B262_BOT=${BOT2} で別ボットを主役にして実行する方法もあります。lines=[${dailyLines.join(" | ").slice(0, 500)}]`
        );
      }
      const dailyNeedles = [
        `【本日のマロン依頼】${todayDisplayName}`,
        `必要数: ${dailyRequired} 個`,
        `${dailyRewardCoins}C ＋ おまかせ種 1 個`,
        "入手先:",
      ];
      const dailyMissing = dailyNeedles.filter((n) => !dailyJoined.includes(n));
      if (dailyMissing.length > 0) {
        throw new Error(`/cook daily missing needles: ${dailyMissing.join(", ")} lines=[${dailyLines.join(" | ").slice(0, 500)}]`);
      }
      ctx.note(`/cook daily: ${dailyLines.join(" | ").slice(0, 600)}`);

      const guideNotes = [];
      for (const page of [2, 3]) {
        const win = await openGuiCommand(bot, `/cook guide ${page}`);
        const { info, text } = await expectGuidePage(bot, win, page);
        guideNotes.push(
          `guide${page}: page=${info.current}/${info.total} reps=[${GUIDE_PAGE_REPS[page].join(",")}] len=${text.length}`
        );
        await closeWindowSafe(bot);
        await ctx.sleep(250);
      }
      return `db=ok daily_request=${todayIngredientId}(${todayDisplayName}) required=${dailyRequired} reward=${dailyRewardCoins}C /cook daily ok; ${guideNotes.join("; ")}`;
    }, 180_000);

    // 2. 種ショップ（マロン解放後）: 解放 → 導線探索 → 12種確認 → トマトの種1個購入（-100C・PDC確認）
    await ctx.step("2. 種ショップ購入（マロン解放後・12種表示・トマトの種 -100C）", async () => {
      const bot = bots[BOT1];
      const unlockOut = await rcon(`fuguvillager unlock ${BOT1} food b238-live-test-fixture`);
      ctx.note(`unlock food -> ${unlockOut.slice(0, 200)}`);
      if (!unlockOut.includes(BOT1) || !(unlockOut.includes("解放しました") || unlockOut.includes("解放済み"))) {
        throw new Error(`fuguvillager unlock food output unexpected: ${unlockOut.slice(0, 300)}`);
      }
      const grantOut = await rcon(`fugujobs grant ${BOT1} 10000`);
      ctx.note(`fugujobs grant -> ${grantOut.slice(0, 160)}`);
      if (/使い方|不正|オフライン|不明|エラー|失敗|unknown|error/i.test(grantOut)) {
        ctx.note(`fugujobs grant の出力にエラー/不明が含まれるため /fugu asyncreward で代替します: ${grantOut.slice(0, 200)}`);
        const rewardLine = await chatCmd(
          bot,
          "/fugu asyncreward 10000",
          (l) => (/asyncreward submitted/i.test(l) && l.includes("minor=")) || l.includes("asyncreward 失敗"),
          "/fugu asyncreward fallback",
          20_000
        ).catch((err) => {
          throw new Error(
            `fugujobs grant output=[${grantOut.slice(0, 200)}]; /fugu asyncreward fallback failed: ${err.message}`
          );
        });
        ctx.note(`asyncreward fallback -> ${rewardLine.slice(0, 160)}`);
        if (!/asyncreward submitted/i.test(rewardLine) || !rewardLine.includes("minor=")) {
          throw new Error(`fugujobs grant=[${grantOut.slice(0, 200)}] asyncreward=[${rewardLine.slice(0, 200)}]`);
        }
      }
      await rcon(`clear ${BOT1}`);
      await ctx.sleep(300);

      const balanceBeforeMinor = await getBalanceMinor(bot);
      if (balanceBeforeMinor < SEED_PRICE_COINS * 100) {
        throw new Error(`balance before seed purchase too low: ${balanceBeforeMinor} (minor)`);
      }
      const snapBefore = await snapshotInventory(bot);
      ctx.note(
        `before seed purchase: balanceMinor=${balanceBeforeMinor} tomatoPdc=${snapBefore.tomatoPdc} tomatoText=${snapBefore.tomatoText} seedTotal=${snapBefore.seedTotal} inv=[${snapBefore.details}]`
      );

      const win = await openGuiCommand(bot, "/cook shop");
      await waitWindowText(win, ["種ショップ", "クリックして種ショップを開く"], "/cook shop seed-shop entry");
      const seedEntrySlot = findSlotByNeedles(win, ["クリックして種ショップを開く", "種ショップ（12種）", "種ショップ"]);
      if (seedEntrySlot < 0) {
        throw new Error(`seed shop entry not found in /cook shop window: ${guiWindowText(win).slice(0, 800)}`);
      }
      ctx.note(`seed shop entry slot=${seedEntrySlot} text=[${guiSlotText(win.slots[seedEntrySlot]).slice(0, 300)}]`);
      await bot.clickWindow(seedEntrySlot, 0, 0);

      await until(
        "seed shop screen 12 seeds",
        () => {
          const text = guiWindowText(win);
          const hits = SEED_CROPS.filter((c) => text.includes(`${c.seedDisplay} を購入`));
          return text.includes("ショップへ戻る") && hits.length === SEED_CROPS.length ? text : null;
        },
        10_000,
        250
      ).catch((err) => {
        const text = guiWindowText(win);
        const missing = SEED_CROPS.filter((c) => !text.includes(`${c.seedDisplay} を購入`)).map((c) => c.seedDisplay);
        throw new Error(`${err.message} missingSeeds=[${missing.join(",")}] window=[${text.slice(0, 800)}]`);
      });
      const seedScreenText = await readStableWindowText(win);
      const seedMissing = SEED_CROPS.filter((c) => !seedScreenText.includes(`${c.seedDisplay} を購入`)).map(
        (c) => `${c.id}(${c.seedDisplay})`
      );
      if (seedMissing.length > 0) {
        throw new Error(`seed shop screen missing seeds after stable read: ${seedMissing.join(", ")}`);
      }
      try {
        await ctx.shot(bot, "01-b262-seed-shop");
      } catch (err) {
        ctx.note(`shot seed shop failed: ${err.message}`);
      }

      const tomatoSlot = findSlotWhere(win, (t) => t.includes("トマトの種 を購入"));
      if (tomatoSlot < 0) {
        throw new Error(`tomato seed button not found: ${guiWindowText(win).slice(0, 800)}`);
      }
      const buyMark = markMessages(bot);
      await bot.clickWindow(tomatoSlot, 0, 0);
      const buyLine = await waitMessageSince(
        bot,
        buyMark,
        (l) => l.includes("トマトの種") && l.includes("購入しました"),
        "tomato seed purchase",
        20_000
      );
      await closeWindowSafe(bot);
      await ctx.sleep(300);

      const snapAfter = await until(
        "tomato seed in inventory (PDC or display)",
        async () => {
          const snap = await snapshotInventory(bot);
          return snap.tomatoSeed >= 1 ? snap : null;
        },
        15_000,
        150
      ).catch(async (err) => {
        const snap = await snapshotInventory(bot);
        throw new Error(
          `${err.message} tomatoPdc=${snap.tomatoPdc} tomatoText=${snap.tomatoText} inv=[${snap.details}]`
        );
      });
      const balanceAfterMinor = await waitBalanceMinor(
        bot,
        balanceBeforeMinor - SEED_PRICE_COINS * 100,
        "seed purchase balance -100C"
      );
      balanceAfterSeedMinor = balanceAfterMinor;
      ctx.note(
        `seed purchase: msg=[${buyLine}] tomatoPdc=${snapAfter.tomatoPdc} tomatoText=${snapAfter.tomatoText} seedTotal=${snapAfter.seedTotal} balanceMinor=${balanceBeforeMinor}->${balanceAfterMinor} inv=[${snapAfter.details}]`
      );
      return `トマトの種 購入msg ok, 残高 -${SEED_PRICE_COINS}C (minor ${balanceBeforeMinor}->${balanceAfterMinor}), seed PDC tomato x${snapAfter.tomatoPdc}/text x${snapAfter.tomatoText}, 12種表示 ok`;
    }, 180_000);

    // 3. デイリー依頼納品: giveing 3個 → 依頼カード納品（+250C・食材消費・おまかせ種+1）→ 再クリック二重納品なし
    await ctx.step("3. デイリー依頼納品（+250C・食材-3・おまかせ種+1）・二重納品防止", async () => {
      const bot = bots[BOT1];
      if (balanceAfterSeedMinor === null) {
        throw new Error("balanceAfterSeedMinor is not set (step 2 must pass first)");
      }
      // ステップ2で clear 済みのためインベントリに空きがある。念のため満杯時は clear して枠を確保する
      // （その場合は種所持数を 0 から数え直すため、納品前スナップショットを clear 後に取る）。
      const emptySlots = (bot.inventory?.slots || []).filter((s, i) => i >= 9 && i < 45 && !s).length;
      if (emptySlots < 2) {
        ctx.note(`inventory nearly full (empty main/hotbar slots=${emptySlots}); clearing ${BOT1} to make room`);
        await rcon(`clear ${BOT1}`);
        await ctx.sleep(300);
      }

      const giveOut = await rcon(`cook admin giveing ${BOT1} ${todayIngredientId} ${dailyRequired}`);
      if (!giveOut.includes("付与しました")) {
        ctx.note(`giveing ${todayIngredientId} の成功文言を確認できませんでした（個数検証を継続）: ${giveOut.slice(0, 200)}`);
      }
      const snapGiven = await until(
        `daily ingredient x${dailyRequired} in inventory`,
        async () => {
          const snap = await snapshotInventory(bot);
          return snap.ingredient >= dailyRequired ? snap : null;
        },
        15_000,
        150
      );
      const seedBeforeClaim = snapGiven.seedTotal;
      ctx.note(
        `before claim: ingredientPdc=${snapGiven.ingredientPdc} ingredientText=${snapGiven.ingredientText} seedTotal=${seedBeforeClaim} inv=[${snapGiven.details}]`
      );

      const win = await openGuiCommand(bot, "/cook shop");
      await waitWindowText(
        win,
        ["本日のマロン依頼", todayDisplayName, "クリックして納品する"],
        "daily request card (claimable)"
      );
      const cardSlot = findSlotWhere(
        win,
        (t) => t.includes("本日のマロン依頼") && t.includes(todayDisplayName) && t.includes("クリックして納品する")
      );
      if (cardSlot < 0) {
        const fallback = findSlotWhere(win, (t) => t.includes("本日のマロン依頼"));
        throw new Error(
          `daily card (claimable) not found fallback=${fallback} window=[${guiWindowText(win).slice(0, 800)}]`
        );
      }
      ctx.note(`daily card slot=${cardSlot} text=[${guiSlotText(win.slots[cardSlot]).slice(0, 400)}]`);
      const claimMark = markMessages(bot);
      await bot.clickWindow(cardSlot, 0, 0);
      const claimLine = await waitMessageSince(
        bot,
        claimMark,
        (l) => l.includes("マロン依頼完了") && l.includes(todayDisplayName),
        "daily request claim success",
        25_000
      );
      const rewardSeedMatch = claimLine.match(/「([^」]+)」×1 を受け取りました/);
      const rewardSeedDisplay = rewardSeedMatch ? rewardSeedMatch[1] : "(seed name not parsed)";
      await closeWindowSafe(bot);
      await ctx.sleep(300);

      const snapAfterClaim = await snapshotInventory(bot);
      if (snapAfterClaim.ingredient !== 0) {
        throw new Error(
          `daily ingredient not fully consumed: ingredient=${snapAfterClaim.ingredient} (pdc=${snapAfterClaim.ingredientPdc} text=${snapAfterClaim.ingredientText}) inv=[${snapAfterClaim.details}] claim=[${claimLine}]`
        );
      }
      if (snapAfterClaim.seedTotal !== seedBeforeClaim + 1) {
        throw new Error(
          `reward seed delta mismatch: seedTotal ${seedBeforeClaim} -> ${snapAfterClaim.seedTotal}, expected +1 inv=[${snapAfterClaim.details}] claim=[${claimLine}]`
        );
      }
      const balanceBeforeClaimMinor = balanceAfterSeedMinor;
      const balanceAfterClaimMinor = await waitBalanceMinor(
        bot,
        balanceBeforeClaimMinor + dailyRewardCoins * 100,
        "daily claim balance +250C"
      );
      ctx.note(
        `claim ok: msg=[${claimLine}] rewardSeed=${rewardSeedDisplay} ingredient ${snapGiven.ingredient}->${snapAfterClaim.ingredient} seedTotal ${seedBeforeClaim}->${snapAfterClaim.seedTotal} balanceMinor=${balanceBeforeClaimMinor}->${balanceAfterClaimMinor}`
      );

      // 再クリック: 完了後はカードが noop になり、本日完了表示で二重受取できないことを確認する
      const win2 = await openGuiCommand(bot, "/cook shop");
      await waitWindowText(win2, ["本日のマロン依頼", "本日完了"], "daily request card (completed)");
      const doneText = await readStableWindowText(win2);
      if (!doneText.includes("完了済み")) {
        throw new Error(`completed daily card missing 完了済み text: ${doneText.slice(0, 800)}`);
      }
      const doneSlot = findSlotWhere(win2, (t) => t.includes("本日のマロン依頼"));
      if (doneSlot < 0) throw new Error("completed daily card not found on reopen");
      const beforeSecondSnap = await snapshotInventory(bot);
      const secondMark = markMessages(bot);
      await bot.clickWindow(doneSlot, 0, 0);
      await ctx.sleep(1_800);
      const secondLines = messagesSince(bot, secondMark);
      if (secondLines.some((l) => l.includes("マロン依頼完了"))) {
        throw new Error(`second daily click produced a second success message: ${secondLines.join(" | ")}`);
      }
      await closeWindowSafe(bot);
      await ctx.sleep(300);
      const afterSecondSnap = await snapshotInventory(bot);
      if (afterSecondSnap.seedTotal !== beforeSecondSnap.seedTotal || afterSecondSnap.ingredient !== beforeSecondSnap.ingredient) {
        throw new Error(
          `second daily click changed inventory: seed ${beforeSecondSnap.seedTotal}->${afterSecondSnap.seedTotal} ingredient ${beforeSecondSnap.ingredient}->${afterSecondSnap.ingredient} inv=[${afterSecondSnap.details}]`
        );
      }
      const balanceAfterSecondMinor = await waitBalanceMinor(bot, balanceAfterClaimMinor, "second daily click balance unchanged");
      ctx.note(
        `second click noop ok: completed card text confirmed, no second success msg (lines=${secondLines.length}), seedTotal=${afterSecondSnap.seedTotal} ingredient=${afterSecondSnap.ingredient} balanceMinor=${balanceAfterSecondMinor}`
      );
      try {
        await ctx.shot(bot, "02-b262-daily-completed");
      } catch (err) {
        ctx.note(`shot daily completed failed: ${err.message}`);
      }
      return `納品完了 msg=[${claimLine.slice(0, 160)}] 残高 +${dailyRewardCoins}C seed+1(${rewardSeedDisplay}) ingredient ${snapGiven.ingredient}->0; 再クリックで二重納品なし`;
    }, 180_000);

    // 4. 回帰確認: /cook guide 1 と /cook shop の依頼/種導線・既存ガイド表示
    await ctx.step("4. ガイド1・ショップ導線の回帰確認", async () => {
      const bot = bots[BOT1];
      const winGuide = await openGuiCommand(bot, "/cook guide 1");
      const { info, text: guideText } = await expectGuidePage(bot, winGuide, 1);
      if (!guideText.includes("マロンの種ショップ 100C")) {
        throw new Error(`/cook guide 1 missing seed shop source text (100C): ${guideText.slice(0, 800)}`);
      }
      await closeWindowSafe(bot);
      await ctx.sleep(250);

      const winShop = await openGuiCommand(bot, "/cook shop");
      await waitWindowText(
        winShop,
        ["本日のマロン依頼", "種ショップ", "クリックして種ショップを開く", "自給自足ガイド"],
        "shop regression entries"
      );
      const shopText = await readStableWindowText(winShop);
      const shopInfo = parseGuiPageInfo(winShop);
      if (!shopInfo || shopInfo.current !== 1 || shopInfo.total !== 3) {
        throw new Error(`/cook shop guide pageInfo=${JSON.stringify(shopInfo)}, expected 1/3`);
      }
      const shopRepsMissing = GUIDE_PAGE_REPS[1].filter((n) => !shopText.includes(n));
      if (shopRepsMissing.length > 0) {
        throw new Error(`/cook shop guide page1 reps missing: ${shopRepsMissing.join(", ")}`);
      }
      if (!shopText.includes(todayDisplayName)) {
        throw new Error(`/cook shop daily card missing today ingredient '${todayDisplayName}'`);
      }
      await closeWindowSafe(bot);
      return `guide1: page=${info.current}/${info.total} reps+種ショップ100C文言 ok; shop: 本日のマロン依頼(${todayDisplayName})・種ショップ導線・自給自足ガイド page=${shopInfo.current}/${shopInfo.total} reps ok`;
    }, 120_000);

    ctx.note(
      "B-262サマリ: admin status/daily取得、/cook guide 2・3、種ショップ12種＋トマトの種購入(-100C・PDC)、デイリー納品(+250C・食材-3・おまかせ種+1・二重納品なし)、guide1/shop回帰 を確認（詳細は各ステップ結果と上記note参照）。Companion画面は Mineflayer から操作できないため本シナリオ対象外（チェストGUI経路で担保）。"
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
    for (const name of [BOT1, BOT2]) {
      try {
        await rcon(`effect clear ${name}`);
        await rcon(`clear ${name}`);
      } catch {
        // ignore
      }
    }
  }
}
