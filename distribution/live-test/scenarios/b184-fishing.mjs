// B-184 FuguFishing live verification:
// (a) Plugin load, 67 species / status, SQLite WAL schema v1 & integrity_check
// (b) Simulated catches (incl. Nether lava fish), world record, dex & 10-species milestone claim
// (c) Fish market sell & 25,000 daily cap enforcement
// (d) Bait & display kit shop purchase (100% SINK)
// (e) Aquarium & Gyotaku placement, adding fish, entity count & 0-orphan check, protection, safe removal
// (f) 10-min tournament start/score/end & prize payout
// (g) GachaFishingListener coexistence check
// (h) /menu adventure fishing entry & HubPanelProvider / Chest GUI verification
// (i) B-255 67 species: manbo give + fish_id PDC / custom item_model check

import { spawnSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";

export const budgetMs = 10 * 60 * 1000;

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const COMMAND_GAP_MS = 11_000;
const AX = 170;
const AY = 120;
const AZ = 170;

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

function assertVerify(serverHome) {
  if (!serverHome) throw new Error("FUGU_SERVER is not set");
  const folder = path.basename(serverHome.replace(/[\\/]+$/, ""));
  if (
    serverHome.includes("コピー") ||
    serverHome.includes("26.2 - ") ||
    !(folder === "26.2" || /^slot-[1-9]\d*$/.test(folder) || /^b238-ephemeral(?:-[a-z0-9]+)+$/i.test(folder))
  ) {
    throw new Error(`refusing server path ${serverHome}`);
  }
}

function sqlJson(db, sql, params) {
  const script = [
    "import sqlite3, json, sys, time",
    "db, sql, params = sys.argv[1], sys.argv[2], json.loads(sys.argv[3])",
    'uri = "file:" + db + "?mode=ro"',
    "last = 'sqlite'",
    "for attempt in range(6):",
    "    try:",
    "        con = sqlite3.connect(uri, uri=True, timeout=8)",
    "        try:",
    "            cur = con.execute(sql, params)",
    "            cols = [d[0] for d in cur.description] if cur.description else []",
    "            print(json.dumps([dict(zip(cols, row)) for row in cur.fetchall()], ensure_ascii=True))",
    "            break",
    "        finally:",
    "            con.close()",
    "    except sqlite3.OperationalError as err:",
    "        last = str(err)",
    "        if 'locked' not in last and 'busy' not in last:",
    "            raise",
    "        time.sleep(0.25)",
    "else:",
    "    raise SystemExit(last)",
    "",
  ].join("\n");
  const py = path.join(os.tmpdir(), `fugu-b184-sql-${process.pid}.py`);
  fs.writeFileSync(py, script, "utf8");
  const res = spawnSync("python", [py, db.replaceAll("\\", "/"), sql, JSON.stringify(params || [])], {
    encoding: "utf8",
    windowsHide: true,
  });
  if (res.status !== 0) {
    throw new Error((res.stderr || res.stdout || "sql failed").trim().slice(0, 400));
  }
  return JSON.parse(res.stdout || "[]");
}

function parseBalance(text) {
  const match = strip(text).match(/残高=([0-9]+(?:\.[0-9]+)?)/);
  if (!match) throw new Error(`no balance in: ${strip(text)}`);
  return Number(match[1]);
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

function parseEntityCount(text) {
  const s = strip(text);
  if (s.includes("Test failed")) return 0;
  const m = s.match(/count:\s*(\d+)/i);
  if (m) return Number(m[1]);
  const m2 = s.match(/(\d+)/);
  return m2 ? Number(m2[1]) : 0;
}

export async function run(ctx) {
  const serverHome = process.env.FUGU_SERVER;
  assertVerify(serverHome);
  const fishingDir = path.join(serverHome, "plugins", "FuguFishing");
  const fishingDb = path.join(fishingDir, "fishing.db");
  const lastCmd = new Map();
  const createdDisplayIds = [];
  let bot1 = null;
  let bot2 = null;

  function fQuery(sql, params = []) {
    return sqlJson(fishingDb, sql, params);
  }

  async function rcon(command) {
    return strip(await ctx.rcon.command(command));
  }

  async function pause(bot) {
    const at = (lastCmd.get(bot.username) || 0) + COMMAND_GAP_MS;
    const wait = at - Date.now();
    if (wait > 0) await ctx.sleep(wait);
    lastCmd.set(bot.username, Date.now());
  }

  async function balance(bot) {
    await pause(bot);
    const wait = ctx.bots.waitMessage(bot, (line) => strip(line).includes("残高="), 20_000);
    bot.chat("/fugu balance");
    return parseBalance(await wait);
  }

  async function command(bot, text, matcher, timeoutMs = 25_000) {
    await pause(bot);
    const wait = ctx.bots.waitMessage(bot, (line) => matcher(strip(line)), timeoutMs);
    bot.chat(text);
    return strip(await wait);
  }

  // B-238: display-kit equipment (aquarium/gyotaku) settles into Core mail;
  // claim it via /fugu claim (bait remains a direct purchase).
  async function claimMailbox(bot) {
    const heard = ctx.bots
      .waitMessage(bot, (line) => /claimStatus=CLAIMED|郵便を .*受け取りました|mailbox empty/.test(strip(line)), 6_000)
      .catch(() => null);
    await pause(bot);
    bot.chat("/fugu claim");
    const line = await heard;
    if (line) ctx.note(`claim: ${strip(line)}`);
    await ctx.sleep(400);
  }

  async function openWindowByChat(bot, chatCmd, titleMatcher, timeoutMs = 20_000) {
    await pause(bot);
    const winPromise = new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        bot.removeListener("windowOpen", onOpen);
        reject(new Error(`window did not open for ${chatCmd}`));
      }, timeoutMs);
      function onOpen(win) {
        const t = windowTitle(win);
        if (!titleMatcher || titleMatcher(t)) {
          clearTimeout(timer);
          bot.removeListener("windowOpen", onOpen);
          resolve(win);
        }
      }
      bot.on("windowOpen", onOpen);
    });
    bot.chat(chatCmd);
    return winPromise;
  }

  async function waitUntil(label, fn, timeoutMs = 20_000) {
    const deadline = Date.now() + timeoutMs;
    let lastErr = "";
    while (Date.now() < deadline) {
      try {
        if (await fn()) return;
      } catch (err) {
        lastErr = String(err);
      }
      await ctx.sleep(300);
    }
    throw new Error(`timeout waiting for ${label}${lastErr ? `: ${lastErr}` : ""}`);
  }

  function countFishItems(bot) {
    const names = new Set(["cod", "salmon", "tropical_fish", "pufferfish"]);
    return bot.inventory.items().filter((i) => names.has(i.name)).reduce((s, i) => s + i.count, 0);
  }

  async function equipHotbar(bot, itemName) {
    const deadline = Date.now() + 8_000;
    let item = null;
    while (Date.now() < deadline) {
      item = bot.inventory.items().find((i) => i.name === itemName);
      if (item) break;
      await ctx.sleep(150);
    }
    if (!item) throw new Error(`no ${itemName} in ${bot.username} inventory`);
    if (item.slot >= 36 && item.slot <= 44) {
      bot.setQuickBarSlot(item.slot - 36);
    } else {
      await bot.equip(item, "hand");
    }
    await ctx.sleep(250);
    return item;
  }

  try {
    await ctx.step("(a)(g) プラグイン起動・SQLite v1整合・既存Gacha共存・/menu連携確認", async () => {
      bot1 = await ctx.bots.join(BOT1);
      bot2 = await ctx.bots.join(BOT2);
      await rcon(`gamemode survival ${BOT1}`);
      await rcon(`gamemode survival ${BOT2}`);
      await rcon(`clear ${BOT1}`);
      await rcon(`clear ${BOT2}`);
      await rcon(`fish admin resetdaily ${BOT1}`);

      const pluginsOut = await rcon("plugins");
      for (const req of ["FuguFishing", "FuguGacha", "FuguCommandHub", "FuguCore"]) {
        if (!pluginsOut.includes(req)) {
          throw new Error(`missing required plugin ${req}: ${pluginsOut}`);
        }
      }

      const statusOut = await rcon("fish admin status");
      ctx.note(statusOut);
      if (!statusOut.includes("species=67") || !statusOut.includes("db=ok")) {
        throw new Error(`unexpected fish admin status: ${statusOut}`);
      }

      if (!fs.existsSync(fishingDb)) throw new Error(`missing ${fishingDb}`);
      const uv = Number(fQuery("PRAGMA user_version")[0].user_version);
      if (uv < 2) throw new Error(`expected user_version>=2, got ${uv}`);
      const integ = fQuery("PRAGMA integrity_check")[0];
      if (String(integ.integrity_check).toLowerCase() !== "ok") {
        throw new Error(`integrity_check failed: ${JSON.stringify(integ)}`);
      }
      const tables = new Set(fQuery("SELECT name FROM sqlite_master WHERE type='table'").map((r) => r.name));
      for (const req of [
        "schema_meta",
        "fish_dex",
        "world_records",
        "fish_displays",
        "tourney_history",
        "player_daily_sell",
        "player_prefs",
        "dex_milestones",
        "fish_sell_audit",
      ]) {
        if (!tables.has(req)) throw new Error(`missing fishing.db table ${req}`);
      }

      let b1 = await balance(bot1);
      if (b1 < 10_000) {
        const g1 = await rcon(`fugujobs grant ${BOT1} 15000`);
        if (/使い方|不正|オフライン|不明|エラー/.test(g1)) throw new Error(`fugujobs grant failed for ${BOT1}: ${g1}`);
        await waitUntil(`${BOT1} balance >= 10000`, async () => (await balance(bot1)) >= 10_000, 12_000);
        b1 = await balance(bot1);
      }
      let b2 = await balance(bot2);
      if (b2 < 2_000) {
        const g2 = await rcon(`fugujobs grant ${BOT2} 5000`);
        if (/使い方|不正|オフライン|不明|エラー/.test(g2)) throw new Error(`fugujobs grant failed for ${BOT2}: ${g2}`);
        await waitUntil(`${BOT2} balance >= 2000`, async () => (await balance(bot2)) >= 2_000, 12_000);
        b2 = await balance(bot2);
      }

      return `plugins+SQLite v1 ok, ${BOT1}=${b1.toFixed(2)}, ${BOT2}=${b2.toFixed(2)}`;
    }, 120_000);

    await ctx.step("(b) 溶岩釣り模擬釣獲・世界記録・図鑑10種＆マイルストーン・/fish classic GUI", async () => {
      const netherOut = await rcon(`fish admin catch ${BOT1} NETHER_LAVA`);
      ctx.note(netherOut);
      if (!netherOut.includes("模擬釣獲を付与:")) {
        throw new Error(`nether catch failed: ${netherOut}`);
      }
      await waitUntil("inventory received lava fish", () => countFishItems(bot1) >= 1, 8_000);

      const tenSpecies = [
        "funa", "aji", "iwashi", "kawa_fugu", "kasago",
        "dojou", "namazu", "piranha", "wakasagi", "mekura_uo",
      ];
      for (const sp of tenSpecies) {
        await rcon(`fish admin catch ${BOT1} ${sp}`);
      }
      const whaleOut = await rcon(`fish admin catch ${BOT1} starlight_whale`);
      ctx.note(whaleOut);

      const bot1Uuid = (bot1.player && bot1.player.uuid) || bot1.uuid;
      await waitUntil("fish_dex >= 10 and starlight_whale world_record", () => {
        const dexCnt = fQuery("SELECT COUNT(*) AS c FROM fish_dex WHERE player_uuid = ?", [bot1Uuid])[0].c;
        const wr = fQuery("SELECT holder_name, size_cm FROM world_records WHERE fish_id = 'starlight_whale'");
        return Number(dexCnt) >= 10 && wr.length === 1;
      }, 10_000);

      // Open 54-slot Chest GUI (/fish classic) and verify title + claim 10-species milestone if unclaimed
      const claimedBefore = fQuery(
        "SELECT COUNT(*) AS c FROM dex_milestones WHERE player_uuid = ? AND milestone_count = 10",
        [bot1Uuid]
      )[0].c;
      const balBefore = await balance(bot1);

      const guiWin = await openWindowByChat(bot1, "/fish classic", (t) => t.includes("本格釣り"));
      if (guiWin.inventoryStart !== 54) {
        throw new Error(`expected 54-slot FishingChestGui, got ${guiWin.inventoryStart}`);
      }
      // Slot 38 = 10-species milestone claim button in DEX tab
      await bot1.clickWindow(38, 0, 0);
      await ctx.sleep(600);
      bot1.closeWindow(guiWin);

      if (Number(claimedBefore) === 0) {
        await waitUntil("milestone 10 recorded", () => {
          const c = fQuery(
            "SELECT COUNT(*) AS c FROM dex_milestones WHERE player_uuid = ? AND milestone_count = 10",
            [bot1Uuid]
          )[0].c;
          return Number(c) === 1;
        }, 8_000);
        const balAfter = await balance(bot1);
        if (balAfter < balBefore + 2000) {
          throw new Error(`expected +2000 milestone reward (${balBefore} -> ${balAfter})`);
        }
      }
      return "nether catch + world_record + dex>=10 + 54-slot GUI + milestone OK";
    }, 150_000);

    await ctx.step("(b2) B-255 新魚 manbo 付与＋PDC(fugu_fishing:fish_id)・custom item_model確認", async () => {
      await rcon(`clear ${BOT1}`);
      const giveOut = await rcon(`fish admin give ${BOT1} manbo 200.0`);
      ctx.note(`give manbo: ${giveOut.slice(0, 200)}`);
      await waitUntil("manbo in inventory", () => countFishItems(bot1) >= 1, 8_000);

      // PDC は b253-cooking-ingredients と同じ直接パスで実読する（全体ダンプではキー名が出てこないため使わない）
      const pdcOut = await rcon(
        `data get entity ${BOT1} Inventory[{id:"minecraft:tropical_fish"}].components."minecraft:custom_data".PublicBukkitValues."fugu_fishing:fish_id"`
      );
      ctx.note(`manbo PDC: ${pdcOut.slice(0, 200)}`);
      if (!pdcOut.includes("manbo")) {
        throw new Error(`manbo fish_id PDC missing: ${pdcOut.slice(0, 300)}`);
      }

      await equipHotbar(bot1, "tropical_fish");
      let lastModelOut = "";
      let heldOut = "";
      try {
        await waitUntil("manbo item_model on SelectedItem", async () => {
          const direct = await rcon(
            `data get entity ${BOT1} SelectedItem.components."minecraft:item_model"`
          );
          lastModelOut = direct;
          if (direct.includes("fugu_fishing:fish_manbo")) {
            heldOut = direct;
            return true;
          }
          const held = await rcon(`data get entity ${BOT1} SelectedItem`);
          lastModelOut = held;
          if (held.includes("fugu_fishing:fish_manbo")) {
            heldOut = held;
            return true;
          }
          return false;
        }, 8_000);
      } catch (err) {
        throw new Error(`manbo custom item_model missing (${lastModelOut.slice(0, 300)}): ${err.message}`);
      }
      ctx.note(`manbo item_model: ${heldOut.slice(0, 300)}`);

      await rcon(`clear ${BOT1}`);
      return "manbo give + fish_id PDC + fugu_fishing:fish_manbo item_model OK";
    }, 90_000);

    await ctx.step("(c)(d) 魚市場売却＆日次25,000上限＋ショップ餌・水槽購入(SINK)", async () => {
      await rcon(`clear ${BOT1}`);
      await rcon(`fish admin resetdaily ${BOT1}`);

      // Give 2 max-price starlight_whale (630.0 cm -> 1.80x = 15,300 coins each): 1st sells, 2nd blocked by 25,000 cap
      await rcon(`fish admin give ${BOT1} starlight_whale 630.0`);
      await rcon(`fish admin give ${BOT1} starlight_whale 630.0`);
      await waitUntil("2 whales in inventory", () => countFishItems(bot1) >= 2, 8_000);

      const balBefore = await balance(bot1);
      const sellOut = await command(bot1, "/fish sell all", (t) => t.includes("で売却しました"));
      ctx.note(sellOut);
      if (!sellOut.includes("日次上限到達分は手元に残しました")) {
        throw new Error(`expected daily cap partial notice, got: ${sellOut}`);
      }
      if (countFishItems(bot1) !== 1) {
        throw new Error(`expected 1 whale remaining after 25k cap, got ${countFishItems(bot1)}`);
      }
      const balAfterSell = await balance(bot1);
      if (balAfterSell < balBefore + 15000) {
        throw new Error(`expected +15300 from first whale (${balBefore} -> ${balAfterSell})`);
      }
      await rcon(`clear ${BOT1}`);
      await rcon(`fish admin resetdaily ${BOT1}`);

      // Buy magma_bait (400C) and aquarium (5000C) via SHOP tab in /fish classic
      // B-238 fixture: aquarium is blocks-trader (Tobii) equipment delivered by Core mail.
      ctx.note("unlock blocks -> " + (await rcon(`fuguvillager unlock ${BOT1} blocks b238-live-test-fixture`)));
      const shopWin = await openWindowByChat(bot1, "/fish classic", (t) => t.includes("本格釣り"));
      await bot1.clickWindow(2, 0, 0); // SLOT_TAB_SHOP
      await ctx.sleep(500);
      await bot1.clickWindow(14, 0, 0); // magma_bait (400C, non-equipment direct purchase)
      await ctx.sleep(500);
      const aquariumDoneP = ctx.bots
        .waitMessage(bot1, (line) => strip(line).includes("購入が確定しました"), 20_000)
        .catch(() => null);
      await bot1.clickWindow(33, 0, 0); // aquarium (5000C, B-238 equipment -> Core mail)
      const aquariumDone = await aquariumDoneP;
      ctx.note(`aquarium purchase settled: ${aquariumDone || "(completion chat not observed; verifying via claim/inventory)"}`);
      await ctx.sleep(600);
      if (bot1.currentWindow) {
        bot1.closeWindow(bot1.currentWindow);
      }
      await claimMailbox(bot1);

      await waitUntil("bought magma_bait + aquarium in inventory", () => {
        const items = bot1.inventory.items();
        return items.some((i) => i.name === "magma_cream") && items.some((i) => i.name === "light_blue_stained_glass");
      }, 8_000);

      const balAfterShop = await balance(bot1);
      if (balAfterShop > balAfterSell - 5399) {
        throw new Error(`expected 5400 SINK debit (${balAfterSell} -> ${balAfterShop})`);
      }
      return `sell+25k cap OK, shop SINK -${(balAfterSell - balAfterShop).toFixed(0)}C OK`;
    }, 150_000);

    await ctx.step("(e) 拠点水槽＆魚拓 設置・魚格納・保護・安全回収・孤立エンティティ0確認", async () => {
      await rcon(`clear ${BOT1}`);
      await rcon(`forceload add ${AX - 4} ${AZ - 4} ${AX + 10} ${AZ + 10}`);
      await rcon(`fill ${AX} ${AY - 1} ${AZ - 2} ${AX + 8} ${AY + 5} ${AZ + 6} minecraft:air`);
      await rcon(`fill ${AX} ${AY - 1} ${AZ - 2} ${AX + 8} ${AY - 1} ${AZ + 6} minecraft:smooth_stone`);
      await rcon(`fill ${AX} ${AY} ${AZ} ${AX + 8} ${AY + 4} ${AZ} minecraft:stone_bricks`);

      const aqMsg = await rcon(`fish admin placedisplay ${BOT1} aquarium ${AX + 2} ${AY} ${AZ + 3}`);
      ctx.note(aqMsg);
      const aqIdMatch = aqMsg.match(/ID:([0-9a-f]{8})/i);
      if (!aqIdMatch) throw new Error(`missing aquarium ID: ${aqMsg}`);
      const aqId = aqIdMatch[1];
      createdDisplayIds.push(aqId);

      const gyoMsg = await rcon(`fish admin placedisplay ${BOT1} gyotaku ${AX + 5} ${AY + 1} ${AZ + 1} SOUTH`);
      ctx.note(gyoMsg);
      const gyoIdMatch = gyoMsg.match(/ID:([0-9a-f]{8})/i);
      if (!gyoIdMatch) throw new Error(`missing gyotaku ID: ${gyoMsg}`);
      const gyoId = gyoIdMatch[1];
      createdDisplayIds.push(gyoId);

      await rcon(`tp ${BOT1} ${AX + 2.5} ${AY} ${AZ + 5.0} 180 0`);
      await rcon(`fish admin give ${BOT1} kuromaguro 135.0`);
      await equipHotbar(bot1, "salmon");
      await bot1.lookAt(bot1.entity.position.offset(0, 0.5, -2.0), true);
      await ctx.sleep(200);
      const addedWait = ctx.bots.waitMessage(bot1, (l) => strip(l).includes("に入れました"), 12_000);
      bot1.activateItem();
      await addedWait;

      await waitUntil("fish_displays stored fish + ItemDisplay entity", async () => {
        const rows = fQuery("SELECT fish_json FROM fish_displays WHERE id = ?", [aqId]);
        if (rows.length !== 1 || !String(rows[0].fish_json).includes("kuromaguro")) return false;
        const cnt = parseEntityCount(
          await rcon(`execute if entity @e[tag=fugu_fishing_display,x=${AX},y=${AY - 1},z=${AZ},dx=10,dy=7,dz=8]`)
        );
        return cnt >= 6;
      }, 10_000);

      // Non-owner protection: bot2 tries breaking aquarium floor block (AX+2, AY-1, AZ+3)
      await rcon(`tp ${BOT2} ${AX + 2.5} ${AY} ${AZ + 1.5} 0 35`);
      await ctx.sleep(300);
      const floorBlock = bot2.blockAt(bot2.entity.position.offset(0, -1, 1.5));
      if (floorBlock && floorBlock.name !== "air") {
        try {
          await bot2.dig(floorBlock);
        } catch {
          // expected cancel
        }
      }
      const floorStill = await rcon(`execute if block ${AX + 2} ${AY - 1} ${AZ + 3} minecraft:smooth_stone`);
      if (!floorStill.includes("Test passed")) {
        throw new Error(`protected aquarium floor block was broken! ${floorStill}`);
      }

      // Safe removal via /fish display remove returns kit + stored fish & leaves 0 entities
      const remAq = await command(bot1, `/fish display remove ${aqId}`, (t) => t.includes("を回収しました"));
      ctx.note(remAq);
      createdDisplayIds.splice(createdDisplayIds.indexOf(aqId), 1);
      const remGyo = await command(bot1, `/fish display remove ${gyoId}`, (t) => t.includes("を回収しました"));
      ctx.note(remGyo);
      createdDisplayIds.splice(createdDisplayIds.indexOf(gyoId), 1);

      await waitUntil("0 display entities remain and kit+fish returned", async () => {
        const left = parseEntityCount(
          await rcon(`execute if entity @e[tag=fugu_fishing_display,x=${AX},y=${AY - 1},z=${AZ},dx=10,dy=7,dz=8]`)
        );
        const hasFish = bot1.inventory.items().some((i) => i.name === "salmon");
        const hasGlass = bot1.inventory.items().some((i) => i.name === "light_blue_stained_glass");
        return left === 0 && hasFish && hasGlass;
      }, 10_000);
      return "Aquarium+Gyotaku placed, fish added, floor protected, removed with 0 orphans + returned items";
    }, 150_000);

    await ctx.step("(f)(h) フィッシング大会賞金支払＆/menu adventure釣り連携確認", async () => {
      const b1Before = await balance(bot1);
      const b2Before = await balance(bot2);

      await rcon("fish admin starttourney RARITY_POINTS 20");
      await rcon(`fish admin catch ${BOT1} kuromaguro`); // 8 pt
      await rcon(`fish admin catch ${BOT2} funa`);       // 1 pt
      const endOut = await rcon("fish admin endtourney");
      ctx.note(endOut);

      await waitUntil("tourney_history recorded", () => {
        const rows = fQuery("SELECT mode, winner_name, participants_count FROM tourney_history ORDER BY id DESC LIMIT 1");
        return rows.length === 1 && rows[0].winner_name === BOT1 && Number(rows[0].participants_count) >= 2;
      }, 10_000);

      await waitUntil("tourney prize balances credited", async () => {
        const b1Now = await balance(bot1);
        const b2Now = await balance(bot2);
        return b1Now >= b1Before + 5000 && b2Now >= b2Before + 2500;
      }, 20_000);

      // Verify /menu adventure contains fishing entry
      const advWin = await openWindowByChat(bot1, "/menu adventure", (t) => t.includes("冒険") || t.includes("ふぐメニュー"));
      const hasRod = (advWin.slots || []).some((s) => s && s.name === "fishing_rod");
      bot1.closeWindow(advWin);
      if (!hasRod) {
        throw new Error("/menu adventure missing fishing_rod entry");
      }

      return "tourney payouts (1st 5k / 2nd 2.5k) + /menu adventure fishing entry OK";
    }, 150_000);
  } finally {
    for (const bot of [bot1, bot2]) {
      if (bot && bot.currentWindow) {
        try {
          bot.closeWindow(bot.currentWindow);
        } catch {
          // ignore
        }
      }
    }
    for (const id of createdDisplayIds) {
      try {
        if (bot1) {
          await command(bot1, `/fish display remove ${id}`, (t) => t.includes("回収") || t.includes("見つかりません"));
        }
      } catch {
        // ignore
      }
    }
    try {
      await rcon("fish admin endtourney");
      await rcon(`clear ${BOT1}`);
      await rcon(`clear ${BOT2}`);
      await rcon(`fish admin resetdaily ${BOT1}`);
      await rcon(`fill ${AX} ${AY - 1} ${AZ - 2} ${AX + 8} ${AY + 5} ${AZ + 6} minecraft:air`);
      await rcon(`forceload remove ${AX - 4} ${AZ - 4} ${AX + 10} ${AZ + 10}`);
    } catch {
      // ignore cleanup
    }
  }
}
