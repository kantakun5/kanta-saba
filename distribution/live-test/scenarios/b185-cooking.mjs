// B-185 v2 verification: FuguCooking end-to-end live scenario.
// Bots: fugubot1 & fugubot2 only (human OP names forbidden).
// Verifies: plugin/pack HTTP ZIP (B-219 unified pack delegation incl. assets/fugu_cooking/),
// 3D crops (plant/bonemeal/harvest), cauldron BotW cooking
// (aged cheese + CAULDRON fugu_ramen w/ torafugu 65.5cm + minigame + /cook toggle +
// B-187 sneak+right-click safety), Epic/Legendary fish guard, 3D iron skillet + upward
// pitch-flick flambe, B-185 v2 four new stations E2E (cutting_board fugu_sashimi rhythm-chop,
// stone_oven margherita_pizza golden-band pull-out, cafe_counter matcha_latte 3-step assembly,
// smoker_hearth smoked_salmon STAGE_0 -> fastforward-smokers 370 -> STAGE_3 ★3 force),
// AI recipes (create + cache hit + bizarre), 1-slot buff replacement + superior potion
// protection + satiety, 3D shared feast platter + 2nd-player gathering bonus + non-owner
// protection + owner chef-journal hospitality count, /cook 54-slot GUI + item protection +
// Shop SINK (seasoning + cafe_counter utensil) + chef-journal 4-axis rank tab +
// chunk-reload restore (skillets/feasts/stations) + zero leftover entities.

import path from "node:path";

export const budgetMs = 18 * 60 * 1000;

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const COMMAND_GAP_MS = 11_000;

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
    // Handle prismarine-nbt wrapped tags ({ type, value })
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
  // B-185 v2 / CookingCommand.adminStatus exact format:
  // crops=%d skillets=%d pots=%d feasts=%d kitchens=%d total=%d pack=%s:%d ai=%s:%s db=%s unified=%s stations=%d smokers=%d dishes=%d
  // (total = crops+skillets+pots+feasts+kitchens visual entities; stations/smokers are DB-runtime counts, not in total)
  const m = s.match(
    /crops=(\d+)\s+skillets=(\d+)\s+pots=(\d+)\s+feasts=(\d+)\s+kitchens=(\d+)\s+total=(\d+)\s+pack=(true|false):(\d+)\s+ai=(true|false):(\S+)\s+db=(ok|err)\s+unified=(true|false)\s+stations=(\d+)\s+smokers=(\d+)\s+dishes=(\d+)/
  );
  if (!m) throw new Error(`unexpected /cook admin status output: ${s}`);
  return {
    raw: s,
    crops: Number(m[1]),
    skillets: Number(m[2]),
    pots: Number(m[3]),
    feasts: Number(m[4]),
    kitchens: Number(m[5]),
    total: Number(m[6]),
    packEnabled: m[7] === "true",
    packPort: Number(m[8]),
    aiEnabled: m[9] === "true",
    aiModel: m[10],
    dbOk: m[11] === "ok",
    unified: m[12] === "true",
    stations: Number(m[13]),
    smokers: Number(m[14]),
    dishes: Number(m[15]),
  };
}

function guiSlotText(item) {
  if (!item) return "";
  const parts = [
    extractComponentText(item.customName),
    extractComponentText(item.lore),
    JSON.stringify(item.customName ?? ""),
    JSON.stringify(item.lore ?? ""),
  ];
  // Modern mineflayer items carry display components under `components`; a bounded
  // safe stringify keeps lore text searchable even when customName/lore are absent.
  try {
    parts.push(JSON.stringify(item).slice(0, 6000));
  } catch {
    // circular item graph — the explicit fields above are enough
  }
  return strip(parts.join("\n"));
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

function escapeRegex(value) {
  return String(value).replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
}

function hasActiveEffect(snbt, effectId) {
  const text = String(snbt ?? "");
  if (!text || text.includes("Found no elements")) return false;
  return text.includes("has the following entity data:") && text.includes(effectId);
}

function effectAmplifier(snbt, effectId) {
  if (!hasActiveEffect(snbt, effectId)) return null;
  const text = String(snbt ?? "");
  const idx = text.indexOf(effectId);
  const win = text.slice(Math.max(0, idx - 120), idx + 120);
  const m = win.match(/amplifier:\s*(\d+)/);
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
  let useSeq = 1;
  let cleanupHandlers = [];

  async function rcon(command) {
    return strip(await ctx.rcon.command(command));
  }

  async function readItemPdcKey(botName, itemId, pdcKey) {
    return rcon(
      `data get entity ${botName} Inventory[{id:"minecraft:${itemId}"}].components."minecraft:custom_data".PublicBukkitValues."${pdcKey}"`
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

  async function chatCmd(bot, text, predicate, label, timeoutMs = 20_000) {
    const nextAt = (lastChatAt.get(bot.username) || 0) + COMMAND_GAP_MS;
    const waitMs = nextAt - Date.now();
    if (waitMs > 0) await ctx.sleep(waitMs);
    lastChatAt.set(bot.username, Date.now());
    const mark = markMessages(bot);
    bot.chat(text);
    return waitMessageSince(bot, mark, predicate, label || text, timeoutMs);
  }

  function countItem(bot, name) {
    return bot.inventory
      .items()
      .filter((it) => it && it.name === name)
      .reduce((sum, it) => sum + it.count, 0);
  }

  async function waitItem(bot, name, minCount = 1, timeoutMs = 8_000) {
    return until(
      `${bot.username} item ${name}x${minCount}`,
      () => (countItem(bot, name) >= minCount ? bot.inventory.items().find((it) => it && it.name === name) : null),
      timeoutMs,
      120
    );
  }

  async function equipItem(bot, itemName) {
    const item = await waitItem(bot, itemName, 1, 8_000);
    if (item.slot >= 36 && item.slot <= 44) {
      bot.setQuickBarSlot(item.slot - 36);
    } else {
      await bot.equip(item, "hand");
    }
    await until(
      `${bot.username} holding ${itemName}`,
      async () => {
        const held = await rcon(`data get entity ${bot.username} SelectedItem.id`);
        return held.includes(`minecraft:${itemName}`);
      },
      4_000,
      120
    );
    return item;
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

  async function selectHotbarSlot(bot, slot, expectedItemName) {
    bot.setQuickBarSlot(slot);
    await until(
      `${bot.username} hotbar.${slot} ${expectedItemName}`,
      async () => {
        const held = await rcon(`data get entity ${bot.username} SelectedItem.id`);
        return held.includes(`minecraft:${expectedItemName}`);
      },
      4_000,
      120
    );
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

  function writeUseAir(bot) {
    useSeq += 1;
    const yaw = bot.entity && Number.isFinite(bot.entity.yaw) ? bot.entity.yaw : 0;
    bot._client.write("use_item", {
      hand: "main_hand",
      sequence: useSeq,
      rotation: {
        x: ((Math.PI - yaw) * 180) / Math.PI,
        y: -80,
      },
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

  async function drainFoodIfFull(bot) {
    if (bot.food <= 16) return;
    await rcon(`effect give ${bot.username} minecraft:hunger 10 255 true`);
    await until(`drain food ${bot.username}`, () => bot.food <= 15, 6_000, 150).catch(() => {});
    await rcon(`effect clear ${bot.username} minecraft:hunger`);
    await ctx.sleep(250);
  }

  async function consumeDishItem(bot, itemName) {
    const item = await equipItem(bot, itemName);
    await drainFoodIfFull(bot);
    await equipItem(bot, itemName);
    try {
      await bot.consume();
    } catch (err) {
      if (!/full/i.test(String(err && err.message))) throw err;
      writeUseAir(bot);
      await ctx.sleep(1_900);
      try {
        bot.deactivateItem();
      } catch {
        // ignore
      }
    }
    await ctx.sleep(350);
    return item;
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

  // ---- B-185 v2 kitchen-station helpers (support block = stone at platform.y-1) ----
  // KitchenStationManager.placeStation runs on sneak right-click of a solid block top;
  // ingredient adds / cooking starts / minigame clicks all target the SAME support block
  // (StationListener kitchen branch resolves the station by support coordinates).
  async function placeStationAt(bot, utensilId, sx, sy, sz) {
    await rcon(`cook admin giveutensil ${bot.username} ${utensilId} 1`);
    await equipItem(bot, "paper"); // all utensil items are PAPER carrying fugu_cooking:utensil_id
    await tpBot(bot, sx - 1.3, sy + 1, sz + 0.5);
    await bot.lookAt(new (bot.entity.position.constructor)(sx + 0.5, sy + 1.2, sz + 0.5), true);
    const mark = markMessages(bot);
    await sneakOn(bot);
    writeBlockPlace(bot, sx, sy, sz, 1, 1.0);
    await waitMessageSince(bot, mark, (l) => l.includes("を設置しました！"), `station ${utensilId} placed`, 8_000);
    await sneakOff(bot);
    const st = await readStatus();
    return st;
  }

  async function addStationIngredient(bot, sx, sy, sz, itemName, addedLabel) {
    await equipItem(bot, itemName);
    const mark = markMessages(bot);
    writeBlockPlace(bot, sx, sy, sz, 1, 1.0);
    await waitMessageSince(bot, mark, (l) => l.includes("投入:"), addedLabel, 8_000);
  }

  function clickStationSupport(bot, sx, sy, sz) {
    writeBlockPlace(bot, sx, sy, sz, 1, 1.0);
  }

  async function recoverStationAt(bot, sx, sy, sz, utensilId) {
    await rcon(`clear ${bot.username}`);
    await ctx.sleep(200);
    await tpBot(bot, sx + 1.5, sy + 1, sz + 0.5);
    await bot.lookAt(new (bot.entity.position.constructor)(sx + 0.5, sy + 1.1, sz + 0.5), true);
    const entity = await findInteractionNear(bot, sx + 0.5, sy + 1, sz + 0.5);
    const mark = markMessages(bot);
    await sneakOn(bot);
    bot.attack(entity);
    await waitMessageSince(bot, mark, (l) => l.includes("と未使用素材を回収しました"), `station ${utensilId} recovered`, 8_000);
    await sneakOff(bot);
    await waitItem(bot, "paper", 1, 5_000);
    await ctx.sleep(150);
    if (
      messagesSince(bot, mark).some(
        (l) => l.includes("オフライン中のショップ購入品") || l.includes("預かり中の料理・調理器具"),
      )
    ) {
      throw new Error(
        `station ${utensilId} recovery must not report an offline shop purchase or held item: ${messagesSince(bot, mark).join(" | ")}`,
      );
    }
    const inv = await readItemPdcKey(bot.username, "paper", "fugu_cooking:utensil_id");
    if (!inv.includes(utensilId)) {
      throw new Error(`recovered utensil ${utensilId} PDC missing: ${inv.slice(0, 300)}`);
    }
  }

  async function readStarsPdc(botName, itemId) {
    // Actual PDC key is fugu_cooking:stars (CookingKeys.STARS, INTEGER) — there is no dish_stars key.
    const out = await readItemPdcKey(botName, itemId, "fugu_cooking:stars");
    const m = out.match(/data:\s*(-?\d+)/) || out.match(/:\s*(-?\d+)\s*$/);
    return m ? Number(m[1]) : null;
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
    throw new Error("no clear air spot found for b185-cooking platform");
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

  try {
    // 1. Plugin startup, resource pack HTTP ZIP check (B-219 unified delegation), bot join, isolated platform
    await ctx.step("1. プラグイン起動・パックHTTP配信(B-219統一)・隔離プラットフォーム準備", async () => {
      const status = await until(
        "/cook admin status db=ok & pack=true",
        async () => {
          const st = await readStatus().catch(() => null);
          return st && st.dbOk && st.packEnabled && st.packPort > 0 ? st : null;
        },
        30_000,
        500
      );
      if (status.dishes !== 40) {
        throw new Error(`expected v2 catalog dishes=40, got dishes=${status.dishes}: ${status.raw}`);
      }

      // B-219: when unified=true, CookingResourcePackService delegates to the FuguCore
      // unified host (boundPort = 8165/8265/8365) serving FuguUnifiedPack.zip, which the
      // auto-detect builder fills from every distribution/resourcepack/<pack>/assets dir
      // (incl. fugu-cooking -> assets/fugu_cooking/). ZIP entry names live in plain text
      // in local headers, so a latin1 scan proves the cooking entries are bundled.
      let packUrl = "";
      let buf = null;
      if (status.unified) {
        const candidates = [
          `http://127.0.0.1:${status.packPort}/FuguUnifiedPack.zip`,
          `http://127.0.0.1:${status.packPort}/packs/FuguUnifiedPack.zip`,
        ];
        let lastErr = "";
        for (const url of candidates) {
          try {
            const res = await fetch(url);
            if (res.status !== 200) {
              lastErr = `${url} status=${res.status}`;
              continue;
            }
            packUrl = url;
            buf = Buffer.from(await res.arrayBuffer());
            break;
          } catch (err) {
            lastErr = `${url} err=${err && err.message ? err.message : String(err)}`;
          }
        }
        if (!buf) {
          throw new Error(`unified pack fetch failed (delegated port=${status.packPort}): ${lastErr}`);
        }
        if (buf.length < 50_000 || buf[0] !== 0x50 || buf[1] !== 0x4b) {
          throw new Error(`invalid/too-small unified ZIP from ${packUrl}: len=${buf.length} bytes=${buf[0]},${buf[1]}`);
        }
        if (!buf.toString("latin1").includes("assets/fugu_cooking/")) {
          throw new Error(`unified pack ${packUrl} (${buf.length}B) lacks assets/fugu_cooking/ entries; rebuild FuguUnifiedPack.zip`);
        }
      } else {
        packUrl = `http://127.0.0.1:${status.packPort}/FuguCooking3D.zip`;
        const res = await fetch(packUrl);
        if (res.status !== 200) {
          throw new Error(`pack HTTP status=${res.status} url=${packUrl}`);
        }
        buf = Buffer.from(await res.arrayBuffer());
        if (buf.length < 100 || buf[0] !== 0x50 || buf[1] !== 0x4b) {
          throw new Error(`invalid ZIP header from ${packUrl}: len=${buf.length} bytes=${buf[0]},${buf[1]}`);
        }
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

      return `db=ok unified=${status.unified} dishes=${status.dishes} pack=${packUrl} (${buf.length}B PK) platform=(${platform.cx},${platform.y},${platform.cz})`;
    }, 180_000);

    // 2. 3D custom crops (plant, bonemeal, harvest, status count)
    await ctx.step("2. 3Dカスタム作物（植え付け・骨粉成長・収穫・掃除）", async () => {
      const cropX = platform.cx + 2;
      const cropY = platform.y;
      const cropZ = platform.cz;
      await rcon(`setblock ${cropX + 1} ${cropY - 1} ${cropZ} minecraft:water`);
      await rcon(`setblock ${cropX} ${cropY - 1} ${cropZ} minecraft:farmland[moisture=7]`);
      await waitBlock(bots[BOT1], cropX, cropY - 1, cropZ, "farmland");
      await tpBot(bots[BOT1], cropX - 1.2, cropY, cropZ + 0.5);

      const before = await readStatus();
      await rcon(`clear ${BOT1}`);
      await rcon(`cook admin giveseed ${BOT1} rice 2`);
      await equipItem(bots[BOT1], "wheat_seeds");
      await bots[BOT1].lookAt(bots[BOT1].entity.position.constructor ? new (bots[BOT1].entity.position.constructor)(cropX + 0.5, cropY, cropZ + 0.5) : bots[BOT1].entity.position, true);
      writeBlockPlace(bots[BOT1], cropX, cropY - 1, cropZ, 1, 1.0);

      const plantedStatus = await until(
        "crops count increased after planting",
        async () => {
          const st = await readStatus();
          return st.crops >= before.crops + 2 ? st : null;
        },
        6_000
      );
      const cropInteraction = await findInteractionNear(bots[BOT1], cropX + 0.5, cropY, cropZ + 0.5);

      // Bonemeal up to 3 times (each advances 1..2 stages up to stage 3)
      await rcon(`give ${BOT1} minecraft:bone_meal 6`);
      await equipItem(bots[BOT1], "bone_meal");
      const mealBefore = countItem(bots[BOT1], "bone_meal");
      for (let i = 0; i < 3; i += 1) {
        writeBlockPlace(bots[BOT1], cropX, cropY - 1, cropZ, 1, 1.0);
        await ctx.sleep(250);
      }
      const mealAfter = countItem(bots[BOT1], "bone_meal");
      if (mealAfter >= mealBefore) {
        throw new Error(`bonemeal was not consumed: ${mealBefore} -> ${mealAfter}`);
      }

      // Extra bonemeal must NOT be consumed once mature (stage=3)
      writeBlockPlace(bots[BOT1], cropX, cropY - 1, cropZ, 1, 1.0);
      await ctx.sleep(250);
      const mealAfterMature = countItem(bots[BOT1], "bone_meal");
      if (mealAfterMature !== mealAfter) {
        throw new Error(`expected mature crop not to consume bonemeal: ${mealAfter} -> ${mealAfterMature}`);
      }

      // Harvest via empty-hand right click on farmland / crop Interaction
      await rcon(`clear ${BOT1}`);
      await ctx.sleep(200);
      await selectEmptyHotbarSlot(bots[BOT1]);
      writeBlockPlace(bots[BOT1], cropX, cropY - 1, cropZ, 1, 1.0);
      const harvestedStatus = await until(
        "crops count back to 0 after harvest",
        async () => {
          const st = await readStatus();
          return st.crops === before.crops ? st : null;
        },
        6_000
      );

      // Verify rice ingredient + seed dropped or picked up
      await until(
        "harvested rice + seed drop",
        async () => {
          const invOk = countItem(bots[BOT1], "wheat") >= 1 && countItem(bots[BOT1], "wheat_seeds") >= 1;
          if (invOk) return true;
          const itemsNear = parseEntityCount(
            await rcon(`execute if entity @e[type=minecraft:item,x=${cropX},y=${cropY},z=${cropZ},distance=..5]`)
          );
          return itemsNear >= 2;
        },
        5_000
      );

      await rcon(`kill @e[type=minecraft:item,x=${cropX},y=${cropY},z=${cropZ},distance=..6]`);
      await rcon(`setblock ${cropX} ${cropY - 1} ${cropZ} minecraft:stone`);
      await rcon(`setblock ${cropX + 1} ${cropY - 1} ${cropZ} minecraft:stone`);
      await rcon(`clear ${BOT1}`);
      return `crop entities ${before.crops}->${plantedStatus.crops}->${harvestedStatus.crops} meal=${mealBefore}->${mealAfter} interactionId=${cropInteraction.id}`;
    }, 60_000);

    // 3. BotW cauldron cooking, /cook toggle, aged cheese, CAULDRON fugu_ramen + minigame, B-187 safety
    // v2 allocation note: fugu_sashimi moved CAULDRON -> CUTTING_BOARD (verified in Step 5B).
    // There is no fugu_chiri in DishCatalog; the CAULDRON dish consuming torafugu is
    // fugu_ramen （特製ふぐラーメン）: mat:WHEAT + tag:ANY_FISH + ing:tonkotsu_bacon + ing:dashi_kombu,
    // category HEARTY_MEAT -> base material cooked_beef.
    await ctx.step("3. 大釜調理(/cook toggle・熟成チーズ・特製ふぐラーメン火加減・B-187共存)", async () => {
      const caulX = platform.cx + 2;
      const caulY = platform.y + 1;
      const caulZ = platform.cz;
      await rcon(`setblock ${caulX} ${platform.y} ${caulZ} minecraft:campfire[lit=true]`);
      await rcon(`setblock ${caulX} ${caulY} ${caulZ} minecraft:water_cauldron[level=3]`);
      await waitBlock(bots[BOT1], caulX, caulY, caulZ, "water_cauldron");
      await tpBot(bots[BOT1], caulX - 1.3, platform.y, caulZ + 0.5);
      await bots[BOT1].lookAt(new (bots[BOT1].entity.position.constructor)(caulX + 0.5, caulY + 0.8, caulZ + 0.5), true);

      // /cook toggle twice -> verify mode switches both directions and ends ON
      const toggle1 = await chatCmd(
        bots[BOT1],
        "/cook toggle",
        (t) => t.includes("調理ミニゲームを「"),
        "/cook toggle #1"
      );
      const toggle2 = await chatCmd(
        bots[BOT1],
        "/cook toggle",
        (t) => t.includes("調理ミニゲームを「"),
        "/cook toggle #2"
      );
      if (toggle1 === toggle2) {
        throw new Error(`/cook toggle did not alternate: ${toggle1} vs ${toggle2}`);
      }
      if (!toggle2.includes("ON")) {
        await chatCmd(bots[BOT1], "/cook toggle", (t) => t.includes("ON"), "/cook toggle back to ON");
      }

      // B-187 coexistence on empty cauldron: sneak + right-click must NOT open GUI or trigger cooking
      await rcon(`clear ${BOT1}`);
      await selectEmptyHotbarSlot(bots[BOT1]);
      const b187Mark1 = markMessages(bots[BOT1]);
      await sneakOn(bots[BOT1]);
      writeBlockPlace(bots[BOT1], caulX, caulY, caulZ, 1, 1.0);
      await ctx.sleep(450);
      await sneakOff(bots[BOT1]);
      if (bots[BOT1].currentWindow) {
        await closeWindowSafe(bots[BOT1]);
        throw new Error("B-187 violation: sneak+right-click on empty cauldron opened CookingGui");
      }
      if (messagesSince(bots[BOT1], b187Mark1).some((l) => l.includes("大釜") || l.includes("完成"))) {
        throw new Error(`B-187 violation on empty cauldron: ${messagesSince(bots[BOT1], b187Mark1).join(" | ")}`);
      }

      // Aged cheese sub-recipe: milk_bucket + rock_salt -> aged_cheese x2 + empty bucket
      await rcon(`give ${BOT1} minecraft:milk_bucket 1`);
      await rcon(`cook admin giveing ${BOT1} rock_salt 1`);
      await equipItem(bots[BOT1], "milk_bucket");
      const milkMark = markMessages(bots[BOT1]);
      writeBlockPlace(bots[BOT1], caulX, caulY, caulZ, 1, 1.0);
      await waitMessageSince(bots[BOT1], milkMark, (l) => l.includes("投入: 牛乳"), "milk added");

      await equipItem(bots[BOT1], "paper");
      const saltMark = markMessages(bots[BOT1]);
      writeBlockPlace(bots[BOT1], caulX, caulY, caulZ, 1, 1.0);
      await waitMessageSince(bots[BOT1], saltMark, (l) => l.includes("投入: 岩塩"), "rock_salt added");

      await selectEmptyHotbarSlot(bots[BOT1]);
      const cheeseMark = markMessages(bots[BOT1]);
      writeBlockPlace(bots[BOT1], caulX, caulY, caulZ, 1, 1.0);
      await waitMessageSince(
        bots[BOT1],
        cheeseMark,
        (l) => l.includes("熟成チーズ ×2"),
        "aged_cheese completion",
        10_000
      );
      await waitItem(bots[BOT1], "bucket", 1, 5_000);
      await waitItem(bots[BOT1], "paper", 2, 5_000);
      const cheeseInv = await readItemPdcKey(BOT1, "paper", "fugu_cooking:ingredient_id");
      if (!cheeseInv.includes("aged_cheese")) {
        throw new Error(`aged_cheese PDC missing from inventory: ${cheeseInv.slice(0, 300)}`);
      }

      // Standard dish: fugu_ramen (wheat + tonkotsu_bacon + dashi_kombu + torafugu 65.5cm caught by fugubot2)
      await rcon(`clear ${BOT1}`);
      await rcon(`cook admin giveing ${BOT1} dashi_kombu 1`);
      await rcon(`cook admin giveing ${BOT1} tonkotsu_bacon 1`);
      await rcon(`give ${BOT1} minecraft:wheat 1`);
      await rcon(`cook admin givefish ${BOT1} torafugu 65.5 ${BOT2}`);

      await equipItem(bots[BOT1], "kelp");
      const kombuMark = markMessages(bots[BOT1]);
      writeBlockPlace(bots[BOT1], caulX, caulY, caulZ, 1, 1.0);
      await waitMessageSince(bots[BOT1], kombuMark, (l) => l.includes("投入: だし昆布"), "dashi_kombu added");

      // B-187 coexistence with 1 ingredient in pot: sneak + empty-hand right-click must NOT start cooking
      await selectEmptyHotbarSlot(bots[BOT1]);
      const b187Mark2 = markMessages(bots[BOT1]);
      await sneakOn(bots[BOT1]);
      writeBlockPlace(bots[BOT1], caulX, caulY, caulZ, 1, 1.0);
      await ctx.sleep(450);
      await sneakOff(bots[BOT1]);
      const b187Status = await readStatus();
      if (b187Status.pots !== 1 || messagesSince(bots[BOT1], b187Mark2).some((l) => l.includes("火加減") || l.includes("完成"))) {
        throw new Error(`B-187 violation with loaded cauldron: pots=${b187Status.pots}`);
      }

      await equipItem(bots[BOT1], "wheat");
      const wheatMark = markMessages(bots[BOT1]);
      writeBlockPlace(bots[BOT1], caulX, caulY, caulZ, 1, 1.0);
      await waitMessageSince(bots[BOT1], wheatMark, (l) => l.includes("投入: 小麦"), "wheat added");

      await equipItem(bots[BOT1], "paper");
      const baconMark = markMessages(bots[BOT1]);
      writeBlockPlace(bots[BOT1], caulX, caulY, caulZ, 1, 1.0);
      await waitMessageSince(bots[BOT1], baconMark, (l) => l.includes("投入: 豚骨ベーコン"), "tonkotsu_bacon added");

      await equipItem(bots[BOT1], "pufferfish");
      const fishMark = markMessages(bots[BOT1]);
      writeBlockPlace(bots[BOT1], caulX, caulY, caulZ, 1, 1.0);
      await waitMessageSince(bots[BOT1], fishMark, (l) => l.includes("投入: トラフグ"), "torafugu added");

      // Start minigame cooking with empty hand
      await selectEmptyHotbarSlot(bots[BOT1]);
      const cookMark = markMessages(bots[BOT1]);
      writeBlockPlace(bots[BOT1], caulX, caulY, caulZ, 1, 1.0);
      await waitMessageSince(bots[BOT1], cookMark, (l) => l.includes("火加減 ["), "cauldron minigame start", 6_000);

      // Perform 2 heat-bar clicks to finish minigame
      await ctx.sleep(350);
      writeBlockPlace(bots[BOT1], caulX, caulY, caulZ, 1, 1.0);
      await ctx.sleep(450);
      writeBlockPlace(bots[BOT1], caulX, caulY, caulZ, 1, 1.0);
      await waitMessageSince(
        bots[BOT1],
        cookMark,
        (l) => l.includes("特製ふぐラーメン") || l.includes("本日のまかないボーナス"),
        "fugu_ramen complete",
        12_000
      );

      // HEARTY_MEAT category base material is cooked_beef (CookingItems.baseMaterialForCategory)
      await waitItem(bots[BOT1], "cooked_beef", 1, 5_000);
      const ramenDish = await readItemPdcKey(BOT1, "cooked_beef", "fugu_cooking:dish_id");
      const ramenCredit = await readItemPdcKey(BOT1, "cooked_beef", "fugu_cooking:fish_credit");
      if (!ramenDish.includes("fugu_ramen") || !ramenCredit.includes(BOT2) || !ramenCredit.includes("65.5cm")) {
        throw new Error(`fugu_ramen missing dish/fish credit: dish=${ramenDish} credit=${ramenCredit}`);
      }
      await ctx.shot(bots[BOT1], "01-cauldron-fugu-ramen");
      return `toggle=(${toggle1} -> ${toggle2}) cheese+bucket ok; fugu_ramen w/ ${BOT2} 65.5cm ok; B-187 ok`;
    }, 90_000);

    // 4. Epic/Legendary fish confirmation guard
    await ctx.step("4. Epic/Legendary魚 誤調理確認ガード＆スニーク中止", async () => {
      const caulX = platform.cx + 2;
      const caulY = platform.y + 1;
      const caulZ = platform.cz;
      await rcon(`clear ${BOT1}`);
      await rcon(`cook admin givefish ${BOT1} golden_fugu_king 250.0 ${BOT2}`);
      await equipItem(bots[BOT1], "pufferfish");

      const warnMark = markMessages(bots[BOT1]);
      writeBlockPlace(bots[BOT1], caulX, caulY, caulZ, 1, 1.0);
      const warnLine = await waitMessageSince(
        bots[BOT1],
        warnMark,
        (l) => l.includes("希少魚（") && l.includes("もう一度右クリックで確定"),
        "legendary fish guard warning"
      );

      if (countItem(bots[BOT1], "pufferfish") !== 1) {
        throw new Error("golden_fugu_king was consumed on first click despite guard");
      }
      const midStatus = await readStatus();
      if (midStatus.pots !== 0) {
        throw new Error(`expected pots=0 while guarded, got ${midStatus.pots}`);
      }

      // Cancel guard via sneak
      const cancelMark = markMessages(bots[BOT1]);
      await sneakOn(bots[BOT1]);
      const cancelLine = await waitMessageSince(
        bots[BOT1],
        cancelMark,
        (l) => l.includes("希少魚の調理をキャンセルしました"),
        "fish guard sneak cancel"
      );
      await sneakOff(bots[BOT1]);
      if (countItem(bots[BOT1], "pufferfish") !== 1) {
        throw new Error("golden_fugu_king missing after sneak cancel");
      }

      // Clean cauldron & campfire
      await rcon(`setblock ${caulX} ${caulY} ${caulZ} minecraft:air`);
      await rcon(`setblock ${caulX} ${platform.y} ${caulZ} minecraft:air`);
      await rcon(`clear ${BOT1}`);
      return `guard=(${warnLine}) cancel=(${cancelLine})`;
    }, 60_000);

    // 5. Placed 3D iron skillet & upward mouse-pitch flick flambe
    await ctx.step("5. 設置3D鉄フライパン＆マウスピッチ上振りフランベ", async () => {
      const skX = platform.cx - 2;
      const skY = platform.y;
      const skZ = platform.cz;
      await rcon(`setblock ${skX} ${skY} ${skZ} minecraft:soul_campfire[lit=true]`);
      await waitBlock(bots[BOT1], skX, skY, skZ, "soul_campfire");
      await tpBot(bots[BOT1], skX + 1.4, platform.y, skZ + 0.5);
      await bots[BOT1].lookAt(new (bots[BOT1].entity.position.constructor)(skX + 0.5, skY + 0.45, skZ + 0.5), true);

      await rcon(`clear ${BOT1}`);
      await rcon(`cook admin giveskillet ${BOT1} 1`);
      await equipItem(bots[BOT1], "paper");

      const placeMark = markMessages(bots[BOT1]);
      await sneakOn(bots[BOT1]);
      writeBlockPlace(bots[BOT1], skX, skY, skZ, 1, 0.5);
      await waitMessageSince(bots[BOT1], placeMark, (l) => l.includes("鉄フライパンを設置しました"), "skillet placed");
      await sneakOff(bots[BOT1]);

      const afterPlace = await readStatus();
      if (afterPlace.skillets !== 2) {
        throw new Error(`expected skillets=2 (display+interaction), got ${afterPlace.skillets}`);
      }
      if (countItem(bots[BOT1], "paper") !== 0) {
        throw new Error("iron_skillet item was not consumed on placement");
      }

      // Add lava_steak ingredients: wagyu_sirloin + chili + rock_salt (hotbar slots 0, 1, 2)
      await rcon(`cook admin giveing ${BOT1} wagyu_sirloin 1`);
      await rcon(`cook admin giveing ${BOT1} chili 1`);
      await rcon(`cook admin giveing ${BOT1} rock_salt 1`);
      await ctx.sleep(300);
      for (const slot of [0, 1, 2]) {
        await selectHotbarSlot(bots[BOT1], slot, "paper");
        const addMark = markMessages(bots[BOT1]);
        writeBlockPlace(bots[BOT1], skX, skY, skZ, 1, 0.5);
        await waitMessageSince(bots[BOT1], addMark, (l) => l.includes("投入:"), `skillet add slot ${slot}`);
      }

      const loadedStatus = await readStatus();
      if (loadedStatus.skillets !== 5) {
        throw new Error(`expected skillets=5 with 3 ingredients, got ${loadedStatus.skillets}`);
      }

      await selectEmptyHotbarSlot(bots[BOT1]);
      bots[BOT1].physicsEnabled = true;
      await bots[BOT1].look(0, -0.5, true);
      await ctx.sleep(200);

      const cookMark = markMessages(bots[BOT1]);
      writeBlockPlace(bots[BOT1], skX, skY, skZ, 1, 0.5);
      await waitMessageSince(bots[BOT1], cookMark, (l) => l.includes("鍋振り ["), "skillet minigame start", 6_000);

      // Upward mouse-pitch flicks during the 3 flambé windows (~700..2075, ~2250..3625, ~3800..5175ms)
      let pitchFlips = 0;
      for (const waitBeforeMs of [750, 1450, 1450]) {
        await bots[BOT1].look(0, -0.55, true);
        await ctx.sleep(waitBeforeMs);
        const flipMark = markMessages(bots[BOT1]);
        await bots[BOT1].look(0, 0.65, true);
        await ctx.sleep(220);
        if (messagesSince(bots[BOT1], flipMark).some((l) => l.includes("ナイス鍋振り"))) {
          pitchFlips += 1;
        }
      }
      bots[BOT1].physicsEnabled = false;

      await waitMessageSince(
        bots[BOT1],
        cookMark,
        (l) => l.includes("溶岩ステーキ") || l.includes("本日のまかないボーナス"),
        "lava_steak completion",
        10_000
      );
      if (pitchFlips < 1) {
        throw new Error("expected at least 1 upward pitch-flick flambé success");
      }
      await waitItem(bots[BOT1], "cooked_beef", 1, 5_000);
      const steakInv = await readItemPdcKey(BOT1, "cooked_beef", "fugu_cooking:dish_id");
      if (!steakInv.includes("lava_steak")) {
        throw new Error(`lava_steak PDC missing: ${steakInv.slice(0, 300)}`);
      }
      await bots[BOT1].lookAt(new (bots[BOT1].entity.position.constructor)(skX + 0.5, skY + 0.45, skZ + 0.5), true);
      await ctx.sleep(250);
      await ctx.shot(bots[BOT1], "02-skillet-flambe-lava-steak");
      await rcon(`clear ${BOT1}`);
      return `skillets=${afterPlace.skillets}->${loadedStatus.skillets}, pitchFlips=${pitchFlips}/3, lava_steak ok`;
    }, 90_000);

    // 5B. B-185 v2 four new kitchen stations E2E (cutting board / stone oven / cafe counter / smoker hearth)
    // Support blocks are the stone floor (platform.y-1); all interactions target the support block.
    // Recipes (DishCatalog v2, exact tokens):
    //   cutting_board  fugu_sashimi      = tag:ANY_FISH + ing:dashi_kombu                    -> cooked_salmon
    //   stone_oven     margherita_pizza  = mat:WHEAT + ing:tomato + ing:aged_cheese + ing:herb -> cooked_beef
    //   cafe_counter   matcha_latte      = ing:tea_leaf + mat:MILK_BUCKET + mat:HONEY_BOTTLE  -> pumpkin_pie
    //   smoker_hearth  smoked_salmon     = tag:ANY_FISH + ing:rock_salt + ing:herb            -> cooked_salmon
    // Minigame windows (CookingMinigameEngine): cutting [700,2100,3500]+1050ms/5200ms,
    // cafe [650,2150,3650]+1150ms/5400ms, stone oven golden progress [0.48,0.72]/6500ms.
    await ctx.step("5B. v2新4器具E2E(まな板リズム切り・石窯黄金帯・喫茶3段階・燻製★3早送り)", async () => {
      const sy = platform.y - 1;
      const cutPos = { x: platform.cx - 4, z: platform.cz - 2 };
      const ovenPos = { x: platform.cx + 4, z: platform.cz - 2 };
      const cafePos = { x: platform.cx + 4, z: platform.cz + 2 };
      const smokerPos = { x: platform.cx - 4, z: platform.cz + 2 };
      const bot = bots[BOT1];

      await rcon(`clear ${BOT1}`);
      const stationsStart = (await readStatus()).stations;

      // --- cutting board: fugu_sashimi, 3 rhythm-chop clicks ---
      const cutPlaced = await placeStationAt(bot, "cutting_board", cutPos.x, sy, cutPos.z);
      if (cutPlaced.stations !== stationsStart + 1) {
        throw new Error(`cutting_board placement did not bump stations: ${cutPlaced.raw}`);
      }
      await rcon(`cook admin giveing ${BOT1} dashi_kombu 1`);
      await addStationIngredient(bot, cutPos.x, sy, cutPos.z, "kelp", "dashi_kombu -> cutting board");
      await rcon(`cook admin givefish ${BOT1} torafugu 45.0 ${BOT2}`);
      await addStationIngredient(bot, cutPos.x, sy, cutPos.z, "pufferfish", "torafugu -> cutting board");

      await selectEmptyHotbarSlot(bot);
      await bot.lookAt(new (bot.entity.position.constructor)(cutPos.x + 0.5, sy + 1.1, cutPos.z + 0.5), true);
      const cutStartMark = markMessages(bot);
      clickStationSupport(bot, cutPos.x, sy, cutPos.z);
      await waitMessageSince(bot, cutStartMark, (l) => l.includes("リズム切りの合図"), "cutting minigame start", 8_000);
      // 3 beats at elapsed ~900 / ~2300 / ~3700ms (windows +1050ms wide)
      await ctx.sleep(750);
      clickStationSupport(bot, cutPos.x, sy, cutPos.z);
      await ctx.sleep(1_400);
      clickStationSupport(bot, cutPos.x, sy, cutPos.z);
      await ctx.sleep(1_400);
      clickStationSupport(bot, cutPos.x, sy, cutPos.z);
      await waitMessageSince(
        bot,
        cutStartMark,
        (l) => l.includes("完成！") && l.includes("ふぐ刺し"),
        "fugu_sashimi complete (cutting board)",
        12_000
      );
      await waitItem(bot, "cooked_salmon", 1, 5_000);
      const sashDish = await readItemPdcKey(BOT1, "cooked_salmon", "fugu_cooking:dish_id");
      const sashCredit = await readItemPdcKey(BOT1, "cooked_salmon", "fugu_cooking:fish_credit");
      if (!sashDish.includes("fugu_sashimi")) {
        throw new Error(`cutting_board fugu_sashimi PDC missing: ${sashDish.slice(0, 300)}`);
      }
      if (!sashCredit.includes(BOT2)) {
        throw new Error(`cutting_board fugu_sashimi fish credit missing (${BOT2}): ${sashCredit.slice(0, 300)}`);
      }

      // --- stone oven: margherita_pizza, pull out in the golden band ---
      await rcon(`clear ${BOT1}`);
      await placeStationAt(bot, "stone_oven", ovenPos.x, sy, ovenPos.z);
      await rcon(`give ${BOT1} minecraft:wheat 1`);
      await addStationIngredient(bot, ovenPos.x, sy, ovenPos.z, "wheat", "wheat -> stone oven");
      await rcon(`cook admin giveing ${BOT1} tomato 1`);
      await addStationIngredient(bot, ovenPos.x, sy, ovenPos.z, "paper", "tomato -> stone oven");
      await rcon(`cook admin giveing ${BOT1} aged_cheese 1`);
      await addStationIngredient(bot, ovenPos.x, sy, ovenPos.z, "paper", "aged_cheese -> stone oven");
      await rcon(`cook admin giveing ${BOT1} herb 1`);
      await addStationIngredient(bot, ovenPos.x, sy, ovenPos.z, "fern", "herb -> stone oven");

      await selectEmptyHotbarSlot(bot);
      await bot.lookAt(new (bot.entity.position.constructor)(ovenPos.x + 0.5, sy + 1.1, ovenPos.z + 0.5), true);
      const ovenStartMark = markMessages(bot);
      clickStationSupport(bot, ovenPos.x, sy, ovenPos.z);
      await waitMessageSince(bot, ovenStartMark, (l) => l.includes("焼き色が黄金帯"), "stone oven minigame start", 8_000);
      // Pull out exactly when the browning bar enters the golden band ("■こんがり帯")
      const goldenMark = markMessages(bot);
      await waitMessageSince(bot, goldenMark, (l) => l.includes("こんがり帯"), "stone oven golden band", 9_000);
      clickStationSupport(bot, ovenPos.x, sy, ovenPos.z);
      await waitMessageSince(
        bot,
        ovenStartMark,
        (l) => l.includes("完成！") && l.includes("石窯マルゲリータ"),
        "margherita_pizza complete (stone oven)",
        12_000
      );
      await waitItem(bot, "cooked_beef", 1, 5_000);
      const pizzaDish = await readItemPdcKey(BOT1, "cooked_beef", "fugu_cooking:dish_id");
      if (!pizzaDish.includes("margherita_pizza")) {
        throw new Error(`stone_oven margherita_pizza PDC missing: ${pizzaDish.slice(0, 300)}`);
      }

      // --- cafe counter: matcha_latte, 3-step assembly (shake -> cream -> finish) ---
      await rcon(`clear ${BOT1}`);
      await placeStationAt(bot, "cafe_counter", cafePos.x, sy, cafePos.z);
      await rcon(`cook admin giveing ${BOT1} tea_leaf 1`);
      await addStationIngredient(bot, cafePos.x, sy, cafePos.z, "paper", "tea_leaf -> cafe counter");
      await rcon(`give ${BOT1} minecraft:milk_bucket 1`);
      await addStationIngredient(bot, cafePos.x, sy, cafePos.z, "milk_bucket", "milk_bucket -> cafe counter");
      await rcon(`give ${BOT1} minecraft:honey_bottle 1`);
      await addStationIngredient(bot, cafePos.x, sy, cafePos.z, "honey_bottle", "honey_bottle -> cafe counter");

      await selectEmptyHotbarSlot(bot);
      await bot.lookAt(new (bot.entity.position.constructor)(cafePos.x + 0.5, sy + 1.1, cafePos.z + 0.5), true);
      const cafeStartMark = markMessages(bot);
      clickStationSupport(bot, cafePos.x, sy, cafePos.z);
      await waitMessageSince(bot, cafeStartMark, (l) => l.includes("シェイク→クリーム→仕上げの合図"), "cafe minigame start", 8_000);
      // 3 steps at elapsed ~900 / ~2350 / ~3800ms (windows +1150ms wide)
      await ctx.sleep(750);
      clickStationSupport(bot, cafePos.x, sy, cafePos.z);
      await ctx.sleep(1_450);
      clickStationSupport(bot, cafePos.x, sy, cafePos.z);
      await ctx.sleep(1_450);
      clickStationSupport(bot, cafePos.x, sy, cafePos.z);
      await waitMessageSince(
        bot,
        cafeStartMark,
        (l) => l.includes("完成！") && l.includes("特製抹茶ラテ"),
        "matcha_latte complete (cafe counter)",
        12_000
      );
      await waitItem(bot, "pumpkin_pie", 1, 5_000);
      const latteDish = await readItemPdcKey(BOT1, "pumpkin_pie", "fugu_cooking:dish_id");
      if (!latteDish.includes("matcha_latte")) {
        throw new Error(`cafe_counter matcha_latte PDC missing: ${latteDish.slice(0, 300)}`);
      }

      // --- smoker hearth: smoked_salmon, STAGE_0 check -> fast-forward 370s -> STAGE_3 ★3 collect ---
      await rcon(`clear ${BOT1}`);
      await placeStationAt(bot, "smoker_hearth", smokerPos.x, sy, smokerPos.z);
      await rcon(`cook admin givefish ${BOT1} torafugu 60.0 ${BOT2}`);
      await addStationIngredient(bot, smokerPos.x, sy, smokerPos.z, "pufferfish", "torafugu -> smoker hearth");
      await rcon(`cook admin giveing ${BOT1} rock_salt 1`);
      await addStationIngredient(bot, smokerPos.x, sy, smokerPos.z, "paper", "rock_salt -> smoker hearth");
      await rcon(`cook admin giveing ${BOT1} herb 1`);
      await addStationIngredient(bot, smokerPos.x, sy, smokerPos.z, "fern", "herb -> smoker hearth");

      await selectEmptyHotbarSlot(bot);
      await bot.lookAt(new (bot.entity.position.constructor)(smokerPos.x + 0.5, sy + 1.1, smokerPos.z + 0.5), true);
      const smokerStartMark = markMessages(bot);
      clickStationSupport(bot, smokerPos.x, sy, smokerPos.z);
      await waitMessageSince(bot, smokerStartMark, (l) => l.includes("燻製開始！"), "smoker job start", 8_000);
      const smokerActive = await readStatus();
      if (smokerActive.smokers !== 1) {
        throw new Error(`expected smokers=1 after job start: ${smokerActive.raw}`);
      }
      // STAGE_0 confirmation: non-sneak right-click reports remaining aging time.
      // (Sneak+right-click at STAGE_0 would CANCEL the job — never do that here.)
      const stage0Mark = markMessages(bot);
      clickStationSupport(bot, smokerPos.x, sy, smokerPos.z);
      await waitMessageSince(
        bot,
        stage0Mark,
        (l) => l.includes("燻製中") && l.includes("キャンセル"),
        "smoker STAGE_0 aging status",
        8_000
      );
      // Fast-forward past the 360s master threshold, then collect for forced ★★★
      const ffOut = await rcon("cook admin fastforward-smokers 370");
      if (!ffOut.includes("updated=1")) {
        throw new Error(`fastforward-smokers 370 did not update the job: ${ffOut}`);
      }
      const collectMark = markMessages(bot);
      clickStationSupport(bot, smokerPos.x, sy, smokerPos.z);
      await waitMessageSince(
        bot,
        collectMark,
        (l) => l.includes("完成！") && l.includes("熟成スモークサーモン"),
        "smoked_salmon collect",
        12_000
      );
      await waitItem(bot, "cooked_salmon", 1, 5_000);
      const smokeDish = await readItemPdcKey(BOT1, "cooked_salmon", "fugu_cooking:dish_id");
      if (!smokeDish.includes("smoked_salmon")) {
        throw new Error(`smoker_hearth smoked_salmon PDC missing: ${smokeDish.slice(0, 300)}`);
      }
      const smokeStars = await readStarsPdc(BOT1, "cooked_salmon");
      if (smokeStars !== 3) {
        throw new Error(`smoker STAGE_3 collect expected stars=3 (fugu_cooking:stars), got ${smokeStars}`);
      }
      const smokerDone = await readStatus();
      if (smokerDone.smokers !== 0) {
        throw new Error(`expected smokers=0 after collect: ${smokerDone.raw}`);
      }

      await bot.lookAt(new (bot.entity.position.constructor)(smokerPos.x + 0.5, sy + 1.1, smokerPos.z + 0.5), true);
      await ctx.sleep(250);
      await ctx.shot(bot, "02b-v2-four-kitchen-stations");

      // Recover cutting_board / stone_oven / cafe_counter (sneak+left-click, utensil item returned).
      // smoker_hearth stays placed (stations=1) for the Step 9 chunk-reload restore check.
      await recoverStationAt(bot, cutPos.x, sy, cutPos.z, "cutting_board");
      await recoverStationAt(bot, ovenPos.x, sy, ovenPos.z, "stone_oven");
      await recoverStationAt(bot, cafePos.x, sy, cafePos.z, "cafe_counter");
      const afterRecover = await readStatus();
      if (afterRecover.stations !== 1) {
        throw new Error(`expected exactly 1 station left (smoker_hearth) for Step 9 reload check: ${afterRecover.raw}`);
      }
      return `4 stations E2E ok (sashimi/pizza/latte/smoked-salmon★3); recovered 3 utensils, stations=${afterRecover.stations}`;
    }, 240_000);

    // 6. AI creative recipe (first generation + cache hit + bizarre dish)
    await ctx.step("6. AI創作レシピ（生成＋2回目キャッシュヒット＋ゲテモノ珍味）", async () => {
      async function runAiTest(tokens, expectedLabel) {
        await rcon(`clear ${BOT1}`);
        const logAt = ctx.log.length();
        const started = await rcon(`cook admin ai-test ${BOT1} CAULDRON ${tokens}`);
        const comboMatch = started.match(/(ai:[a-z0-9]+)/i);
        if (!comboMatch) {
          throw new Error(`ai-test did not report combo hash: ${started}`);
        }
        const combo = comboMatch[1];
        const pattern = new RegExp(`admin ai-test ok combo=${escapeRegex(combo)}[^\\r\\n]*`);
        const logLine = await until(
          `${expectedLabel} log line (${combo})`,
          () => {
            const match = ctx.log.textSince(logAt).match(pattern);
            return match ? match[0] : null;
          },
          30_000,
          200
        );
        const nameM = logLine.match(/name=(.+?)\s+vessel=/);
        const aiM = logLine.match(/fromAi=(true|false)/);
        const cacheM = logLine.match(/fromCache=(true|false)/);
        const bizM = logLine.match(/bizarre=(true|false)/);
        return {
          combo,
          name: nameM ? nameM[1].trim() : "",
          fromAi: aiM ? aiM[1] === "true" : false,
          fromCache: cacheM ? cacheM[1] === "true" : false,
          bizarre: bizM ? bizM[1] === "true" : false,
          logLine,
        };
      }

      const r1 = await runAiTest("ing:rice ing:truffle mat:SWEET_BERRIES", "ai-test #1");
      if (r1.bizarre || !r1.name) {
        throw new Error(`unexpected ai-test #1 result: ${r1.logLine}`);
      }
      await until(
        "ai-test #1 item delivered",
        () => bots[BOT1].inventory.items().length >= 1,
        5_000
      );

      const r2 = await runAiTest("ing:rice ing:truffle mat:SWEET_BERRIES", "ai-test #2");
      if (r1.fromAi) {
        if (!r2.fromCache || r2.name !== r1.name || r2.bizarre) {
          throw new Error(`ai-test #2 expected cache hit with same name '${r1.name}': ${r2.logLine}`);
        }
      } else {
        if (r2.fromCache || r2.name !== r1.name || r2.bizarre) {
          throw new Error(`ai-test #2 fallback must not pollute cache and stay deterministic '${r1.name}': ${r2.logLine}`);
        }
      }

      const biz = await runAiTest("mat:DIRT mat:ROTTEN_FLESH", "ai-test bizarre");
      if (!biz.bizarre) {
        throw new Error(`expected bizarre=true for DIRT+ROTTEN_FLESH: ${biz.logLine}`);
      }
      await waitItem(bots[BOT1], "cookie", 1, 5_000);
      const bizInv = await readItemPdcKey(BOT1, "cookie", "fugu_cooking:dish_bizarre");
      if (!bizInv.includes("1b")) {
        throw new Error(`bizarre dish missing dish_bizarre=1b PDC: ${bizInv.slice(0, 300)}`);
      }
      await rcon(`clear ${BOT1}`);
      return `ai1=${r1.name}(ai=${r1.fromAi},cache=${r1.fromCache}) ai2=${r2.name}(cache=${r2.fromCache}) bizarre=${biz.name}`;
    }, 120_000);

    // 7. 1-slot buff replacement, superior potion protection, satiety
    await ctx.step("7. 料理バフ1枠制・上位ポーション保護・腹持ち", async () => {
      await rcon(`effect clear ${BOT1}`);
      await rcon(`clear ${BOT1}`);
      await rcon(`effect give ${BOT1} minecraft:speed 120 4 true`);
      await ctx.sleep(300);

      const eff0 = await rcon(`data get entity ${BOT1} active_effects[{id:"minecraft:speed"}]`);
      if (effectAmplifier(eff0, "minecraft:speed") !== 4) {
        throw new Error(`expected Speed V (amp=4) setup, got: ${eff0}`);
      }

      // rainbow_soda ★1 has SPEED II (amp=1), JUMP_BOOST II (amp=1), NIGHT_VISION I (amp=0)
      await rcon(`cook admin give ${BOT1} rainbow_soda 1 1`);
      const sodaMark = markMessages(bots[BOT1]);
      await consumeDishItem(bots[BOT1], "pumpkin_pie");
      await waitMessageSince(
        bots[BOT1],
        sodaMark,
        (l) => l.includes("上位効果保護:") && l.includes("移動速度上昇"),
        "superior speed protection message"
      );

      const speedAfterSoda = await rcon(`data get entity ${BOT1} active_effects[{id:"minecraft:speed"}]`);
      const jumpAfterSoda = await rcon(`data get entity ${BOT1} active_effects[{id:"minecraft:jump_boost"}]`);
      const nvAfterSoda = await rcon(`data get entity ${BOT1} active_effects[{id:"minecraft:night_vision"}]`);
      if (effectAmplifier(speedAfterSoda, "minecraft:speed") !== 4) {
        throw new Error(`Speed V was overwritten by rainbow_soda: ${speedAfterSoda}`);
      }
      if (!hasActiveEffect(jumpAfterSoda, "minecraft:jump_boost") || !hasActiveEffect(nvAfterSoda, "minecraft:night_vision")) {
        throw new Error(`rainbow_soda buffs missing: jump=${jumpAfterSoda} nv=${nvAfterSoda}`);
      }

      // Eat lava_steak ★1 -> replaces rainbow_soda's jump_boost & night_vision, keeps Speed V
      await rcon(`cook admin give ${BOT1} lava_steak 1 1`);
      await consumeDishItem(bots[BOT1], "cooked_beef");

      const speedAfterSteak = await rcon(`data get entity ${BOT1} active_effects[{id:"minecraft:speed"}]`);
      const jumpAfterSteak = await rcon(`data get entity ${BOT1} active_effects[{id:"minecraft:jump_boost"}]`);
      const fireRes = await rcon(`data get entity ${BOT1} active_effects[{id:"minecraft:fire_resistance"}]`);
      const str = await rcon(`data get entity ${BOT1} active_effects[{id:"minecraft:strength"}]`);
      const abs = await rcon(`data get entity ${BOT1} active_effects[{id:"minecraft:absorption"}]`);
      if (effectAmplifier(speedAfterSteak, "minecraft:speed") !== 4) {
        throw new Error(`Speed V lost after 1-slot replacement: ${speedAfterSteak}`);
      }
      if (hasActiveEffect(jumpAfterSteak, "minecraft:jump_boost")) {
        throw new Error(`old dish jump_boost was not replaced by 1-slot rule: ${jumpAfterSteak}`);
      }
      if (!hasActiveEffect(fireRes, "minecraft:fire_resistance") || !hasActiveEffect(str, "minecraft:strength") || !hasActiveEffect(abs, "minecraft:absorption")) {
        throw new Error(`lava_steak buffs missing: fire=${fireRes} str=${str} abs=${abs}`);
      }

      // Eat satiety dish (unaju ★1) -> verify 腹持ち applied & fire_resistance replaced
      await rcon(`cook admin give ${BOT1} unaju 1 1`);
      const satMark = markMessages(bots[BOT1]);
      await consumeDishItem(bots[BOT1], "cooked_salmon");
      await waitMessageSince(bots[BOT1], satMark, (l) => l.includes("腹持ち"), "satiety actionbar");
      const fireAfterUnaju = await rcon(`data get entity ${BOT1} active_effects[{id:"minecraft:fire_resistance"}]`);
      if (hasActiveEffect(fireAfterUnaju, "minecraft:fire_resistance")) {
        throw new Error(`old lava_steak fire_resistance not replaced by unaju: ${fireAfterUnaju}`);
      }
      await rcon(`effect clear ${BOT1}`);
      await rcon(`clear ${BOT1}`);
      return "Speed V protected; 1-slot swap rainbow_soda -> lava_steak -> unaju(satiety) ok";
    }, 90_000);

    // 8. 3D shared feast platter, 2nd-player gathering bonus, non-owner protection
    await ctx.step("8. 3Dシェア食卓・2人目団らんボーナス・非所有者保護", async () => {
      const feastX = platform.cx;
      const feastY = platform.y;
      const feastZ = platform.cz + 2;
      await rcon(`effect clear ${BOT1}`);
      await rcon(`effect clear ${BOT2}`);
      await rcon(`clear ${BOT1}`);
      await rcon(`clear ${BOT2}`);

      // Use ★1 (400s base < 600s cap) so 2nd-player gathering bonus genuinely extends +120s -> 520s
      await rcon(`cook admin give ${BOT1} demon_king_feast 1 6`);
      await equipItem(bots[BOT1], "cooked_beef");
      await tpBot(bots[BOT1], feastX - 1.5, feastY, feastZ + 0.5);
      await bots[BOT1].lookAt(new (bots[BOT1].entity.position.constructor)(feastX + 0.5, feastY, feastZ + 0.5), true);

      const placeMark = markMessages(bots[BOT1]);
      await sneakOn(bots[BOT1]);
      writeBlockPlace(bots[BOT1], feastX, feastY - 1, feastZ, 1, 1.0);
      await waitMessageSince(bots[BOT1], placeMark, (l) => l.includes("を設置しました（全6人前"), "feast placed");
      await sneakOff(bots[BOT1]);

      const afterPlace = await readStatus();
      if (afterPlace.feasts !== 3) {
        throw new Error(`expected feasts=3 (item+text+interaction), got ${afterPlace.feasts}`);
      }

      // Non-owner fugubot2 sneak+left-click must be refused
      await tpBot(bots[BOT2], feastX + 1.5, feastY, feastZ + 0.5);
      const feastEntity2 = await findInteractionNear(bots[BOT2], feastX + 0.5, feastY, feastZ + 0.5);
      const refuseMark = markMessages(bots[BOT2]);
      await sneakOn(bots[BOT2]);
      bots[BOT2].attack(feastEntity2);
      await waitMessageSince(
        bots[BOT2],
        refuseMark,
        (l) => l.includes("この大皿の設置者のみ回収できます"),
        "non-owner feast reclaim refusal"
      );
      await sneakOff(bots[BOT2]);

      // fugubot1 eats 1st serving (6/6 -> 5/6)
      await rcon(`clear ${BOT1}`);
      await selectEmptyHotbarSlot(bots[BOT1]);
      const feastEntity1 = await findInteractionNear(bots[BOT1], feastX + 0.5, feastY, feastZ + 0.5);
      const eat1Mark = markMessages(bots[BOT1]);
      bots[BOT1]._client.write("use_entity", {
        target: feastEntity1.id,
        hand: "main_hand",
        location: { x: 0, y: 0.3, z: 0 },
        sneaking: false,
      });
      await waitMessageSince(bots[BOT1], eat1Mark, (l) => l.includes("残り 5/6 人前"), "bot1 feast serving 5/6");

      // fugubot2 eats 2nd serving (5/6 -> 4/6) -> Gathering bonus (+2m)
      await selectEmptyHotbarSlot(bots[BOT2]);
      const eat2Mark = markMessages(bots[BOT2]);
      bots[BOT2]._client.write("use_entity", {
        target: feastEntity2.id,
        hand: "main_hand",
        location: { x: 0, y: 0.3, z: 0 },
        sneaking: false,
      });
      await waitMessageSince(bots[BOT2], eat2Mark, (l) => l.includes("団らんボーナス +2分"), "gathering bonus");
      await waitMessageSince(bots[BOT2], eat2Mark, (l) => l.includes("残り 4/6 人前"), "bot2 feast serving 4/6");

      const bot2Str = await rcon(`data get entity ${BOT2} active_effects[{id:"minecraft:strength"}]`);
      if (!hasActiveEffect(bot2Str, "minecraft:strength")) {
        throw new Error(`expected strength buff on ${BOT2} from feast: ${bot2Str}`);
      }

      // Chef-journal hospitality: BOT2 (non-owner, first eat on this plate) increments the
      // OWNER's (BOT1) feastGuestsServed counter (FeastDisplayManager.recordFeastHospitality).
      // No chat is guaranteed (first milestone unlocks at 3 guests), so the strict count
      // assertion runs on the /cook rank tab in Step 9; here we only surface a milestone
      // notification if one fires and otherwise continue.
      const hospMark = markMessages(bots[BOT1]);
      await waitMessageSince(
        bots[BOT1],
        hospMark,
        (l) => l.includes("もてなし達成"),
        "optional feast hospitality milestone notice",
        1_500
      ).catch(() => null);

      const feastList = await chatCmd(
        bots[BOT1],
        "/cook feast",
        (l) => l.includes("魔王のフルコース") && l.includes("残り 4/6 人前"),
        "/cook feast list"
      );
      await bots[BOT1].lookAt(new (bots[BOT1].entity.position.constructor)(feastX + 0.5, feastY + 0.35, feastZ + 0.5), true);
      await ctx.sleep(250);
      await ctx.shot(bots[BOT1], "03-feast-gathering-bonus");
      return `feasts=${afterPlace.feasts} nonOwnerRefused; 6->5->4/6 gathering+2m ok; ${feastList}`;
    }, 90_000);

    // 9. /cook 54-slot GUI, item protection, Shop SINK (seasoning + cafe_counter utensil),
    // chef-journal 4-axis rank tab (plan-B: zero coins), chunk-reload restore, zero leftover entities.
    // CookingGui slot map (v2): bottom bar 45=DEX 46=AI_DEX 47=SHOP 48=RANK(シェフ手帳) 49=CHEF;
    // shop tab: 10=secret_dashi 12=special_spice 14=gold_leaf 16=iron_skillet 19=cutting_board
    //           21=stone_oven 23=cafe_counter(400C) 25=smoker_hearth; rank tab header at slot 4.
    await ctx.step("9. /cook 54枠GUI保護・ショップSINK(調味料+喫茶台)・シェフ手帳4軸・再読込復元・残留0", async () => {
      // B-238 fixture: utensils are food-trader (Marron) equipment delivered by Core mail.
      ctx.note("unlock food -> " + (await rcon(`fuguvillager unlock ${BOT1} food b238-live-test-fixture`)));
      await rcon(`fugu grant ${BOT1} 10000`);
      await rcon(`clear ${BOT1}`);
      await ctx.sleep(250);

      async function openCookGui() {
        const nextAt = (lastChatAt.get(BOT1) || 0) + COMMAND_GAP_MS;
        if (nextAt > Date.now()) await ctx.sleep(nextAt - Date.now());
        lastChatAt.set(BOT1, Date.now());
        const winPromise = waitWindow(bots[BOT1], 12_000);
        bots[BOT1].chat("/cook");
        const opened = await winPromise;
        const openedTitle = windowTitle(opened);
        if (!openedTitle.includes("グルメ料理図鑑")) {
          throw new Error(`unexpected /cook GUI title: ${openedTitle}`);
        }
        if (opened.inventoryStart !== 54) {
          throw new Error(`expected 54-slot chest GUI, got inventoryStart=${opened.inventoryStart}`);
        }
        return opened;
      }

      const win = await openCookGui();

      // Item protection check on slot 7 (noop display item: normal click + shift-click)
      await bots[BOT1].clickWindow(7, 0, 0);
      await bots[BOT1].clickWindow(7, 0, 1);
      await ctx.sleep(250);
      if (!win.slots[7] || win.selectedItem || bots[BOT1].inventory.items().length !== 0) {
        throw new Error("GUI item protection failed on slot 7");
      }

      // Shop tab (slot 47): buy cafe_counter utensil first (slot 23, 400C), verify utensil PDC
      await bots[BOT1].clickWindow(47, 0, 0);
      await until(
        "shop tab slots 10/23 populated",
        () => win.slots[10] && win.slots[10].name === "paper" && win.slots[23] && win.slots[23].name === "paper",
        5_000
      );
      const utensilBuyMark = markMessages(bots[BOT1]);
      await bots[BOT1].clickWindow(23, 0, 0); // CAFE_COUNTER shop button
      await waitMessageSince(
        bots[BOT1],
        utensilBuyMark,
        (l) => l.includes("喫茶・スイーツ台") && (l.includes("購入しました") || l.includes("購入が確定しました")),
        "cafe_counter shop purchase"
      );
      await closeWindowSafe(bots[BOT1]);
      // B-238: equipment settlement arrives by Core mail; claim before the PDC read-back.
      await chatCmd(
        bots[BOT1],
        "/fugu claim",
        (l) => /claimStatus=CLAIMED|郵便を .*受け取りました|mailbox empty/.test(l),
        "cafe_counter claim",
        10_000
      ).catch((e) => ctx.note(`claim wait: ${e.message}`));
      await waitItem(bots[BOT1], "paper", 1, 5_000);
      const utensilInv = await readItemPdcKey(BOT1, "paper", "fugu_cooking:utensil_id");
      if (!utensilInv.includes("cafe_counter")) {
        throw new Error(`purchased cafe_counter missing utensil_id PDC: ${utensilInv.slice(0, 300)}`);
      }

      // Reopen shop and buy secret_dashi seasoning (slot 10); clear first so the paper
      // stack read back has exactly one candidate.
      await rcon(`clear ${BOT1}`);
      await ctx.sleep(250);
      const win2 = await openCookGui();
      await bots[BOT1].clickWindow(47, 0, 0);
      await until(
        "shop tab slot 10 populated (2nd open)",
        () => win2.slots[10] && win2.slots[10].name === "paper",
        5_000
      );
      const buyMark = markMessages(bots[BOT1]);
      await bots[BOT1].clickWindow(10, 0, 0);
      await waitMessageSince(bots[BOT1], buyMark, (l) => l.includes("「秘伝のダシ」を購入しました"), "shop purchase");
      await ctx.shot(bots[BOT1], "04-cook-gui-shop-sink");
      await closeWindowSafe(bots[BOT1]);

      await waitItem(bots[BOT1], "paper", 1, 5_000);
      const shopInv = await readItemPdcKey(BOT1, "paper", "fugu_cooking:seasoning_id");
      if (!shopInv.includes("secret_dashi")) {
        throw new Error(`purchased secret_dashi missing from inventory: ${shopInv.slice(0, 300)}`);
      }

      // Chef-journal rank tab (slot 48 / シェフ手帳): plan-B 4-axis display, zero coin rewards.
      // Slot 4 lore carries the four journal counters; milestone items state コイン報酬: 0.
      // Also strictly verifies Step 8 hospitality: BOT2's first feast eat incremented
      // BOT1's 大皿おもてなし人数 to >= 1.
      const win3 = await openCookGui();
      await bots[BOT1].clickWindow(48, 0, 0);
      await until(
        "rank tab chef-journal header at slot 4",
        () => guiSlotText(win3.slots[4]).includes("シェフ手帳"),
        5_000
      );
      const journalText = guiSlotText(win3.slots[4]);
      const allRankText = guiWindowText(win3);
      for (const axisLabel of ["AI創作初考案", "★★★調理（丁寧）", "★★★熟練器具"]) {
        if (!journalText.includes(axisLabel)) {
          throw new Error(`chef-journal rank tab missing axis '${axisLabel}': ${journalText.slice(0, 400)}`);
        }
      }
      const hospMatch = journalText.match(/大皿おもてなし人数:\s*(\d+)\s*人/);
      if (!hospMatch || Number(hospMatch[1]) < 1) {
        throw new Error(`chef-journal hospitality count for ${BOT1} expected >=1 after Step 8, got: ${journalText.slice(0, 400)}`);
      }
      if (!allRankText.includes("コイン報酬: 0")) {
        throw new Error("chef-journal rank tab missing plan-B 'コイン報酬: 0' (zero coin rewards) line");
      }
      // R7-P2-5: act on a claimable/equippable milestone (emerald = achieved &
      // unclaimed, lime_dye = claimed & equippable) so the 05 screenshot is
      // not an inert duplicate of the other GUI shots. A claim grants only
      // seasoning items (no coins/stations), so later status-count reload
      // checks below are unaffected. The GUI redraws in place on click
      // (claim/equip both re-fill the same window), so closeWindowSafe works
      // whether it stays open or closes.
      const rankMilestoneSlots = [19, 20, 21, 28, 29, 30, 37, 38, 39, 41, 42];
      const rankTargetSlot = rankMilestoneSlots.find((slot) => {
        const name = win3.slots[slot]?.name;
        return name === "emerald" || name === "lime_dye";
      });
      if (rankTargetSlot !== undefined) {
        const rankMark = markMessages(bots[BOT1]);
        await bots[BOT1].clickWindow(rankTargetSlot, 0, 0);
        await waitMessageSince(
          bots[BOT1],
          rankMark,
          (l) => l.includes("称号「") || l.includes("シェフ手帳のご褒美"),
          "chef journal title equip/claim",
          5_000,
        );
      } else {
        // Fresh/empty DB: no claimable milestone exists, so confirm the
        // /cook rank guidance chat instead and keep 05 distinct.
        await chatCmd(
          bots[BOT1],
          "/cook help",
          (l) => l.includes("/cook rank"),
          "cook help rank guidance",
          5_000,
        );
      }
      try {
        const yaw = bots[BOT1].entity?.yaw ?? 0;
        const pitch = bots[BOT1].entity?.pitch ?? 0;
        await bots[BOT1].look(yaw + 0.15, pitch, true);
      } catch {
        // Camera nudge is best-effort; the chat confirmation above is the gate.
      }
      await ctx.sleep(150);
      await ctx.shot(bots[BOT1], "05-chef-journal-rank");
      await closeWindowSafe(bots[BOT1]);

      // Chunk unload -> reload restoration check (skillet + feast + station intact, no duplicates)
      const beforeReload = await readStatus();
      if (beforeReload.skillets !== 2 || beforeReload.feasts !== 3 || beforeReload.stations !== 1) {
        throw new Error(`unexpected pre-reload entities: ${beforeReload.raw}`);
      }
      await rcon(`forceload remove ${forceload.x1} ${forceload.z1} ${forceload.x2} ${forceload.z2}`);
      await tpBot(bots[BOT1], platform.cx + 512, platform.y, platform.cz + 512);
      await tpBot(bots[BOT2], platform.cx + 512, platform.y, platform.cz + 515);
      await ctx.sleep(2_500);

      await rcon(`forceload add ${forceload.x1} ${forceload.z1} ${forceload.x2} ${forceload.z2}`);
      await tpBot(bots[BOT1], platform.cx + 0.5, platform.y, platform.cz + 0.5);
      await tpBot(bots[BOT2], platform.cx + 3.5, platform.y, platform.cz + 0.5);
      await ctx.sleep(1_200);

      const afterReload = await readStatus();
      if (
        afterReload.skillets !== beforeReload.skillets ||
        afterReload.feasts !== beforeReload.feasts ||
        afterReload.stations !== beforeReload.stations ||
        afterReload.kitchens !== beforeReload.kitchens
      ) {
        throw new Error(`reload restore mismatch: before=${beforeReload.raw} after=${afterReload.raw}`);
      }

      // Full entity cleanup -> total=0 and stations=0
      await rcon("cook admin clearfeasts");
      await rcon("cook admin clearcrops");
      await rcon("cook admin clearskillets");
      await rcon("cook admin clearstations");
      const cleanStatus = await readStatus();
      if (cleanStatus.total !== 0 || cleanStatus.stations !== 0) {
        throw new Error(`expected total=0 & stations=0 after clear commands, got: ${cleanStatus.raw}`);
      }
      return `GUI 54-slot & Shop SINK (cafe_counter+secret_dashi) ok; journal hospitality=${hospMatch[1]}; reload skillets=${afterReload.skillets} feasts=${afterReload.feasts} stations=${afterReload.stations}; total=0`;
    }, 180_000);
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
