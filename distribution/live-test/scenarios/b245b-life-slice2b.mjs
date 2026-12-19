// B-245b Slice 2B: Fugu Life 2-Bot live verification (verification-fixture=false).
// Steps 1-7 are the Slice 2A regression baseline (b245b-life-slice2a.mjs, unchanged):
// 1. Plugins enabled (FuguLife / FuguCombat / FuguEnchantBridge / FuguRpg), bots join.
// 2. Real quest generation without fixture: life.db has a daily quest set + 3 quests and
//    config.yml keeps verification-fixture: false. Bot1 has an ACTIVE MINER quest.
// 3. Mining natural/server-placed stone blocks by fugubot1 records real activity:
//    job XP, quest progress -> COMPLETED, LIFE_PAY outbox rows -> CONFIRMED via CurrencyService
//    (gross = net = 300*goal, treasury_minor = 0 on the normal no-tax run).
// 4. FLK1 QUEST_CLAIM -> LIFE_QUEST outbox CONFIRMED, rune XP (30%) lands in FuguCombat.
// 5. /life still answers without FuguLife/FuguCombat log errors.
// 6. Anti-farm: a stone the player places (BlockPlaceEvent route) and then breaks records
//    NO activity parent, NO LIFE_PAY outbox row and NO job XP; a natural stone mined right
//    after is still recorded (parent +1, XP +2 = base 4 halved for non-main under B-284,
//    LIFE_PAY CONFIRMED).
// 7. Treasury leg non-fire on the normal run: every outbox row for the player has
//    treasury_minor = 0 and is CONFIRMED (net leg only).
// Slice 2B additions (real container rewards via manual window clicks only):
// 8. Smelting: RCON setblock furnace + give raw_iron/coal; the bot opens the furnace and
//    shift-clicks (fallback: two-step cursor clicks) the items into input/fuel slots, waits
//    for the iron_ingot result, shift-clicks it out. Verifies the miner_smelt parent,
//    JOB_XP/COIN_PAYOUT/RUNE_XP branch claims, LIFE_PAY CONFIRMED gross=net=600
//    treasury=0 (non-main Lv1, coin unchanged), MINER total_xp +4 (base 8 halved,
//    B-284) and FuguCombat life-xp +1 (30% of gained 4).
// 9. Brewing: RCON setblock brewing stand + give water bottle/nether_wart/blaze_powder;
//    manual clicks into bottle/ingredient/fuel slots, wait for the awkward potion,
//    shift-click it out. Verifies the alch_brew parent, JOB_XP/COIN_PAYOUT/RUNE_XP claims,
//    LIFE_PAY CONFIRMED gross=net=1800 treasury=0 (non-main Lv1, coin unchanged),
//    ALCHEMIST total_xp +12 per bottle (base 24 halved, B-284; gained = 12*count) and
//    life-xp rune = floor(12*count*30/100) (count=1 -> 3, 2 -> 7, 3 -> 10). QUEST_PROGRESS claim and ACTIVE alchemist quest progress
//    +1 are asserted only when an ACTIVE ALCHEMIST quest exists that day (daily draw);
//    with none, that part is noted and skipped without failing the step.
//    The brew_rewarded PDC on the taken bottle is covered by unit tests, not probed here.
// No file deletion or config writes here; DB/currency server restore is done by the outer procedure.

import { spawnSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";

// 10 min: Slice 2A flow (steps 1-7) plus Step 8 smelting (~10s cook + DB/rune waits)
// and Step 9 brewing (~20s brew + DB/rune waits) must fit in the worst case.
export const budgetMs = 10 * 60 * 1000;

export const configSwaps = [
  { target: "plugins/FuguCore/config.yml", overlay: "overlays/b245b-life-slice2b.yml" },
];

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const ARENA_X = 50000;
const ARENA_Y = 151;
const ARENA_Z = 50000;
const TARGET = { x: 50000, y: 152, z: 49999 };
// Anti-farm target: player-placed stone at y=151 (one below the natural TARGET column),
// placed on top of the ARENA floor block at y=150. Distinct from TARGET so the natural
// mining route in step 3 is untouched.
const PLACED_FLOOR = { x: 50000, y: 150, z: 49999 };
const PLACED = { x: 50000, y: 151, z: 49999 };
// Slice 2B containers: y=151 in the forceloaded arena (air 151..156), clear of TARGET
// and of the anti-farm placed stone at (50000,151,49999).
const FURNACE_POS = { x: 50000, y: 151, z: 49998 };
const BREW_POS = { x: 50001, y: 151, z: 49998 };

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
    throw new Error(`refusing non-verify server path: ${serverHome}`);
  }
}

function sqlJson(db, sql, params = []) {
  const script = [
    "import sqlite3, json, sys, time",
    "db, sql, params = sys.argv[1], sys.argv[2], json.loads(sys.argv[3])",
    'uri = "file:" + db + "?mode=ro"',
    "last = 'sqlite'",
    "for attempt in range(8):",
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
  const py = path.join(os.tmpdir(), `fugu-b245b-sql-${process.pid}.py`);
  fs.writeFileSync(py, script, "utf8");
  try {
    const res = spawnSync("python", [py, db.replaceAll("\\", "/"), sql, JSON.stringify(params)], {
      encoding: "utf8",
      windowsHide: true,
    });
    if (res.status !== 0) {
      throw new Error((res.stderr || res.stdout || "sql failed").trim().slice(0, 400));
    }
    return JSON.parse(res.stdout || "[]");
  } finally {
    try {
      fs.unlinkSync(py);
    } catch {
      // ignore temp cleanup failure
    }
  }
}

export async function run(ctx) {
  const serverHome = process.env.FUGU_SERVER;
  assertVerify(serverHome);
  const lifeDb = path.join(serverHome, "plugins", "FuguLife", "life.db");
  const lifeConfig = path.join(serverHome, "plugins", "FuguLife", "config.yml");
  const combatPlayersYml = path.join(serverHome, "plugins", "FuguCombat", "players.yml");
  let bot1 = null;
  const lifeWire = { sessionGen: null, worldGen: null, statePages: 0, actionResults: [] };

  function i64(value) {
    const buf = Buffer.alloc(8);
    buf.writeBigInt64BE(BigInt(value), 0);
    return buf;
  }

  function i32(value) {
    const buf = Buffer.alloc(4);
    buf.writeInt32BE(Number(value), 0);
    return buf;
  }

  function str16(value) {
    const bytes = Buffer.from(String(value), "utf8");
    const len = Buffer.alloc(2);
    len.writeUInt16BE(bytes.length, 0);
    return Buffer.concat([len, bytes]);
  }

  function readU64(buf, offset) {
    return Number(buf.readBigInt64BE(offset));
  }

  function readStr16(buf, offset) {
    const len = buf.readUInt16BE(offset);
    const value = buf.toString("utf8", offset + 2, offset + 2 + len);
    return { value, next: offset + 2 + len };
  }

  function buildQuestClaim(sessionGen, worldGen, requestId, expectedVersion, deadlineMs, dayKey, slot, questDefVersion, targetVersion) {
    return Buffer.concat([
      Buffer.from([0x46, 0x4c, 0x4b, 0x31, 1, 0x05]),
      i64(sessionGen),
      i64(worldGen),
      str16(requestId),
      i64(expectedVersion),
      i64(deadlineMs),
      str16(dayKey),
      Buffer.from([slot & 0xff]),
      i32(questDefVersion),
      i64(targetVersion),
    ]);
  }

  function attachLifeWire(bot) {
    try {
      bot._client.write("custom_payload", {
        channel: "minecraft:register",
        data: Buffer.from(
          "fugu:life_s2c\0fugu:life_hud_s2c\0fugu:life_vfx_s2c\0fugu:life_c2s\0",
          "utf8"
        ),
      });
    } catch (err) {
      ctx.note(`register channels failed: ${err.message}`);
    }
    bot._client.on("custom_payload", (packet) => {
      try {
        const channel = packet.channel || packet.channelName;
        if (String(channel).startsWith("fugu:")) {
          lifeWire.channelsSeen = (lifeWire.channelsSeen || 0) + 1;
          if (lifeWire.channelsSeen <= 6) {
            ctx.note(`rx ${channel} len=${packet.data ? packet.data.length : 0}`);
          }
        }
        if (channel !== "fugu:life_s2c") return;
        const data = Buffer.isBuffer(packet.data) ? packet.data : Buffer.from(packet.data || []);
        if (data.length < 6 || data.readUInt32BE(0) !== 0x464c4631 || data[4] !== 1) return;
        const msgType = data[5];
        if (msgType === 0x01 && data.length >= 22) {
          lifeWire.sessionGen = readU64(data, 6);
          lifeWire.worldGen = readU64(data, 14);
          lifeWire.statePages += 1;
        } else if (msgType === 0x02 && data.length >= 24) {
          let off = 6;
          const sessionGen = readU64(data, off);
          off += 8;
          const worldGen = readU64(data, off);
          off += 8;
          const req = readStr16(data, off);
          off = req.next;
          const outcome = data[off];
          off += 1;
          const reason = readStr16(data, off);
          off = reason.next;
          const latestVersion = readU64(data, off);
          lifeWire.actionResults.push({
            sessionGen,
            worldGen,
            requestId: req.value,
            outcome,
            reasonCode: reason.value,
            latestVersion,
          });
        }
      } catch (err) {
        ctx.note(`custom_payload parse warning: ${err.message}`);
      }
    });
  }

  function lQuery(sql, params = []) {
    return sqlJson(lifeDb, sql, params);
  }

  function scalar(sql, params = []) {
    const row = lQuery(sql, params)[0];
    if (!row) return null;
    const value = row.c ?? Object.values(row)[0];
    return value === undefined || value === null ? null : Number(value);
  }

  async function waitUntil(label, fn, timeoutMs = 20_000, pollMs = 250) {
    const deadline = Date.now() + timeoutMs;
    let lastErr = "";
    while (Date.now() < deadline) {
      try {
        const result = await fn();
        if (result) return result;
      } catch (err) {
        lastErr = String(err);
      }
      await ctx.sleep(pollMs);
    }
    throw new Error(`timeout waiting for ${label}${lastErr ? `: ${lastErr}` : ""}`);
  }

  async function collectChatBurst(bot, commandText, settleMs = 1_200) {
    const lines = [];
    const onMsg = (msg) => {
      const s = strip(msg);
      if (s) lines.push(s);
    };
    bot.on("messagestr", onMsg);
    try {
      bot.chat(commandText);
      await ctx.sleep(settleMs);
    } finally {
      bot.removeListener("messagestr", onMsg);
    }
    return lines;
  }

  function fuguLifeLogErrors() {
    const scan = ctx.log.scanErrors();
    return scan.lines.filter((line) => /FuguLife|FuguCombat|dev\.fugu\.life/.test(line.text));
  }

  function assertNoFuguLogErrors(where) {
    const hits = fuguLifeLogErrors();
    if (hits.length > 0) {
      throw new Error(
        `${where} log errors: ${hits.slice(0, 3).map((h) => h.text).join(" || ").slice(0, 600)}`
      );
    }
  }

  function botUuid(name) {
    // Offline-mode UUID (Java UUID.nameUUIDFromBytes("OfflinePlayer:" + name), MD5 v3)
    const res = spawnSync(
      "python",
      [
        "-c",
        "import hashlib,uuid,sys\nd=bytearray(hashlib.md5(('OfflinePlayer:'+sys.argv[1]).encode()).digest());d[6]=(d[6]&0x0f)|0x30;d[8]=(d[8]&0x3f)|0x80;print(uuid.UUID(bytes=bytes(d)))",
        name,
      ],
      { encoding: "utf8", windowsHide: true }
    );
    if (res.status !== 0) throw new Error("offline uuid failed: " + (res.stderr || res.stdout));
    return res.stdout.trim();
  }

  function vec3(bot, x, y, z) {
    const Position = bot.entity.position.constructor;
    return new Position(x, y, z);
  }

  // Server-side block confirmation via RCON `execute if block ...` (source of truth,
  // independent of the bot's client-side block cache).
  async function serverBlockIs(pos, material, windowMs = 1_200, pollMs = 200) {
    const deadline = Date.now() + windowMs;
    let lastReply = "";
    while (Date.now() <= deadline) {
      lastReply = strip(
        await ctx.rcon.command(
          `execute in minecraft:overworld if block ${pos.x} ${pos.y} ${pos.z} minecraft:${material}`
        )
      );
      if (/Test passed|passed/i.test(lastReply)) return true;
      if (Date.now() + pollMs > deadline) break;
      await ctx.sleep(pollMs);
    }
    return false;
  }

  // ---- Slice 2B container helpers (manual window clicks only; no item replace) ----

  function lifeXpValues() {
    if (!fs.existsSync(combatPlayersYml)) return [];
    const yml = fs.readFileSync(combatPlayersYml, "utf8");
    return [...yml.matchAll(/life-xp:\s*(\d+)/g)].map((m) => Number(m[1]));
  }

  function maxLifeXp() {
    const values = lifeXpValues();
    return values.length ? Math.max(...values) : 0;
  }

  function countInv(name) {
    return bot1.inventory
      .items()
      .filter((it) => it.name === name)
      .reduce((sum, it) => sum + it.count, 0);
  }

  function invDump() {
    return bot1.inventory
      .items()
      .map((it) => `${it.name}x${it.count}`)
      .join(",");
  }

  function itemSig(item) {
    if (!item) return "empty";
    let extra = "";
    try {
      extra = JSON.stringify(item.components ?? item.nbt ?? "");
    } catch {
      extra = "";
    }
    return `${item.name}|${item.count}|${extra}`;
  }

  function winSlots() {
    return bot1.currentWindow ? bot1.currentWindow.slots : [];
  }

  function slotDump(from = 0) {
    return winSlots()
      .map((it, i) => (i >= from && it ? `${i}:${it.name}x${it.count}` : null))
      .filter(Boolean)
      .join(",");
  }

  function closeBotWindow() {
    try {
      if (bot1 && bot1.currentWindow) bot1.closeWindow(bot1.currentWindow);
    } catch {
      // ignore close failures; quit in finally is the backstop
    }
  }

  function cursorStack() {
    const win = bot1.currentWindow;
    if (!win) return null;
    // Mineflayer 4.39 Window exposes the cursor-holding stack as selectedItem
    // (b185-cooking uses it the same way); cursorItem/clickedItem fallbacks cover
    // other versions. Shift-clicks never put a stack on the cursor, and fuel that
    // vanilla consumes on insertion leaves the cursor empty, so a non-null result
    // here means a stack really is still held (e.g. mid two-click placement).
    const cursor = win.selectedItem ?? win.cursorItem ?? win.clickedItem;
    return cursor && cursor.name && Number(cursor.count) > 0 ? cursor : null;
  }

  function assertCursorEmpty(label) {
    const cursor = cursorStack();
    if (cursor) {
      throw new Error(`${label}: cursor still holds ${cursor.name}x${cursor.count} after placement`);
    }
  }

  async function blockDataText(pos) {
    return strip(await ctx.rcon.command(`data get block ${pos.x} ${pos.y} ${pos.z}`));
  }

  // Opens the container at blockPos with activateBlock (windowOpen race like b248).
  // Window size is logged, never hard-asserted: raw slots are topSize container slots
  // followed by the 36 player slots (furnace 39 / brewing stand 41 on this stack), and
  // player items are located by scanning window.slots from topSize onward.
  async function openContainerWindow({ blockPos, standPos, expectedNames, topSize, label }) {
    await ctx.rcon.command(`tp ${BOT1} ${standPos.x} ${standPos.y} ${standPos.z} 0 0`);
    await ctx.sleep(500);
    let block = null;
    for (let attempt = 1; attempt <= 3 && !block; attempt++) {
      try {
        block = await waitUntil(
          `${label} block at ${blockPos.x},${blockPos.y},${blockPos.z}`,
          () => {
            const b = bot1.blockAt(vec3(bot1, blockPos.x, blockPos.y, blockPos.z));
            return b && expectedNames.includes(b.name) ? b : null;
          },
          4_000,
          150
        );
      } catch {
        block = null;
      }
      if (!block) {
        await ctx.rcon.command(
          `execute in minecraft:overworld run setblock ${blockPos.x} ${blockPos.y} ${blockPos.z} minecraft:${expectedNames[0]}`
        );
        await ctx.sleep(400);
      }
    }
    if (!block) {
      throw new Error(`${label} block missing at ${blockPos.x},${blockPos.y},${blockPos.z} after setblock retries`);
    }
    let win = null;
    for (let attempt = 1; attempt <= 3 && !win; attempt++) {
      if (bot1.currentWindow) {
        closeBotWindow();
        await ctx.sleep(300);
      }
      await bot1.lookAt(vec3(bot1, blockPos.x + 0.5, blockPos.y + 0.5, blockPos.z + 0.5), true);
      const openedWinP = new Promise((resolve, reject) => {
        const timer = setTimeout(() => {
          bot1.removeListener("windowOpen", onOpen);
          reject(new Error(`${label} window did not open (windowOpen timeout)`));
        }, 3_500);
        function onOpen(opened) {
          clearTimeout(timer);
          bot1.removeListener("windowOpen", onOpen);
          resolve(opened);
        }
        bot1.on("windowOpen", onOpen);
      });
      openedWinP.catch(() => {});
      try {
        await bot1.activateBlock(block);
        win = await openedWinP;
      } catch {
        win = null;
      }
      if (win && win.slots.length < topSize) {
        ctx.note(`${label} attempt ${attempt}: undersized window type=${win.type} slots=${win.slots.length}`);
        closeBotWindow();
        win = null;
      }
      if (!win) await ctx.sleep(300);
    }
    if (!win) {
      throw new Error(
        `${label} window did not open at ${blockPos.x},${blockPos.y},${blockPos.z} ` +
          `(block=${block.name} botPos=${bot1.entity.position} curWin=${bot1.currentWindow ? bot1.currentWindow.type : "none"})`
      );
    }
    ctx.note(`${label} window open type=${win.type} slots=${win.slots.length} topSize=${topSize}`);
    return win;
  }

  function findPlayerSlot(matches, topSize) {
    const slots = winSlots();
    for (let i = topSize; i < slots.length; i++) {
      if (slots[i] && matches(slots[i])) return i;
    }
    return -1;
  }

  // Moves one item from the player inventory into an acceptable container top slot via
  // real window clicks: shift-click first, then the two-step cursor fallback
  // (left-click player slot to pick up, left-click target top slot to place).
  // acceptConsumedFuel (fuel slots only): vanilla consumes fuel the tick it is
  // inserted once a recipe+bottle/ingredient are present (furnace coal, brewing
  // blaze_powder), so the top slot reads empty right after the click and the item
  // is simply gone. When the item has left the player slots and nothing is held
  // on the cursor, treat that as placed at preferredTopSlot instead of failing.
  async function insertItemIntoContainer({ label, playerMatches, topMatches, acceptableTopSlots, preferredTopSlot, topSize, acceptConsumedFuel = false }) {
    const topSlotHas = (idx) => {
      const it = winSlots()[idx];
      return it && topMatches(it) ? it : null;
    };
    const findPlaced = () => {
      for (const idx of acceptableTopSlots) {
        if (topSlotHas(idx)) return { slot: idx };
      }
      return null;
    };
    const fuelConsumed = () =>
      acceptConsumedFuel && findPlayerSlot(playerMatches, topSize) < 0 && !cursorStack();
    const findPlacedOrConsumed = () => {
      const placed = findPlaced();
      if (placed) return placed;
      if (fuelConsumed()) return { slot: preferredTopSlot, consumed: true };
      return null;
    };
    const noteConsumed = () => {
      ctx.note(
        `${label}: fuel consumed immediately on insertion ` +
          `(top slot ${preferredTopSlot}=${itemSig(winSlots()[preferredTopSlot])}, item gone from player slots)`
      );
    };
    const already = findPlaced();
    if (already) return already.slot;

    let playerSlot = findPlayerSlot(playerMatches, topSize);
    if (playerSlot < 0) {
      throw new Error(`${label}: item not found in window player slots [${slotDump(topSize)}]`);
    }
    await bot1.clickWindow(playerSlot, 0, 1);
    await ctx.sleep(250);
    const shifted = await waitUntil(`${label} shift-click into container`, findPlacedOrConsumed, 2_000, 150).catch(() => null);
    if (shifted) {
      if (shifted.consumed) noteConsumed();
      return shifted.slot;
    }

    // Shift-click did not route into an acceptable slot: two-step cursor placement,
    // unless the fuel was already consumed by the shift-click above.
    playerSlot = findPlayerSlot(playerMatches, topSize);
    if (playerSlot < 0) {
      if (fuelConsumed()) {
        noteConsumed();
        return preferredTopSlot;
      }
      throw new Error(
        `${label}: item left player slots but is not in acceptable top slots ${acceptableTopSlots.join(",")} [${slotDump(0)}]`
      );
    }
    await bot1.clickWindow(playerSlot, 0, 0);
    await ctx.sleep(250);
    await bot1.clickWindow(preferredTopSlot, 0, 0);
    await ctx.sleep(250);
    const placed = await waitUntil(
      `${label} cursor placement into slot ${preferredTopSlot}`,
      () => {
        if (topSlotHas(preferredTopSlot)) return { slot: preferredTopSlot };
        // Placed via cursor and consumed by vanilla before the slot update landed.
        if (fuelConsumed()) return { slot: preferredTopSlot, consumed: true };
        return null;
      },
      3_000,
      150
    ).catch(() => null);
    if (!placed) {
      // Put a still-held cursor stack back into the player inventory before failing.
      const backSlot = winSlots().findIndex((it, i) => i >= topSize && !it);
      if (backSlot >= 0) {
        try {
          await bot1.clickWindow(backSlot, 0, 0);
        } catch {
          // ignore recovery failure; the throw below carries the evidence
        }
      }
      throw new Error(`${label}: could not place item into top slot ${preferredTopSlot} [${slotDump(0)}]`);
    }
    if (placed.consumed) noteConsumed();
    return placed.slot;
  }

  try {
    await ctx.step("1. プラグイン有効・ボット参加・クリーン採掘アリーナ準備", async () => {
      const pluginsOut = strip(await ctx.rcon.command("plugins"));
      for (const name of ["FuguLife", "FuguCombat", "FuguEnchantBridge", "FuguRpg"]) {
        if (!pluginsOut.includes(name)) {
          throw new Error(`expected plugin ${name} in plugins output: ${pluginsOut.slice(0, 600)}`);
        }
      }
      const logText = ctx.log.textSince(0);
      for (const pattern of [
        /Error occurred while enabling FuguLife/,
        /Error occurred while enabling FuguCombat/,
        /FuguLife の DB を開けませんでした/,
      ]) {
        if (pattern.test(logText)) throw new Error(`startup failure found: ${pattern}`);
      }
      await ctx.rcon.command("difficulty peaceful");
      await ctx.sleep(400);
      bot1 = await ctx.bots.join(BOT1, 90_000);
      attachLifeWire(bot1);
      await ctx.rcon.command(`effect give ${BOT1} resistance 300 4 true`);
      const bot2 = await ctx.bots.join(BOT2, 90_000);
      await ctx.rcon.command(`effect give ${BOT2} resistance 300 4 true`);
      bot2.physicsEnabled = false;
      for (const cmd of [
        `forceload add 49990 49990 50010 50010`,
        `gamemode survival ${BOT1}`,
        `gamemode survival ${BOT2}`,
        `clear ${BOT1}`,
        `clear ${BOT2}`,
        `effect clear ${BOT1}`,
        `effect clear ${BOT2}`,
      ]) {
        await ctx.rcon.command(cmd);
      }
      await ctx.sleep(700);
      for (const cmd of [
        `fill 49990 150 49990 50010 150 50010 minecraft:stone`,
        `fill 49990 151 49990 50010 156 50010 minecraft:air`,
        `tp ${BOT1} 50000.5 151 50000.5 0 0`,
        `tp ${BOT2} 50008.5 151 50008.5 0 0`,
      ]) {
        const reply = strip(await ctx.rcon.command(cmd));
        if (!/Teleported/i.test(cmd) && /not loaded|error|invalid|unknown|failed/i.test(reply)) {
          throw new Error(`arena prep command failed: ${cmd} -> ${reply.slice(0, 160)}`);
        }
      }
      await ctx.rcon.command(`give ${BOT1} minecraft:diamond_pickaxe 1`);
      await ctx.rcon.command(`effect give ${BOT1} resistance 300 4 true`);
      await ctx.rcon.command(`effect give ${BOT2} resistance 300 4 true`);
      await waitUntil("pickaxe in inventory", () => {
        return bot1.inventory.items().some((it) => String(it.name).includes("diamond_pickaxe"));
      }, 8_000, 200);
      const tool = bot1.inventory.items().find((it) => String(it.name).includes("diamond_pickaxe"));
      await bot1.equip(tool, "hand");
      await ctx.sleep(400);
      ctx.note(
        `bot1 pos=${JSON.stringify(bot1.entity.position)} mode=${bot1.game.gameMode} held=${bot1.heldItem ? bot1.heldItem.name : "none"}`
      );
      for (const name of [BOT1, BOT2]) {
        const posReply = strip(await ctx.rcon.command(`data get entity ${name}`));
        const m = posReply.match(/-?\d+(?:\.\d+)?d?/g);
        if (m) ctx.note(`${name} data head: ${posReply.slice(0, 120)}`);
      }
      assertNoFuguLogErrors("startup");
      return `plugins ok, joined ${BOT1}/${BOT2}, clean arena at ${ARENA_X},${ARENA_Y},${ARENA_Z}`;
    }, 180_000);

    await ctx.step("2. fixture なしで実依頼が生成される (config false + life.db)", async () => {
      if (!fs.existsSync(lifeConfig)) throw new Error(`missing config: ${lifeConfig}`);
      const cfg = fs.readFileSync(lifeConfig, "utf8");
      if (!/verification-fixture:\s*false/.test(cfg)) {
        throw new Error("FuguLife/config.yml must keep verification-fixture: false");
      }
      const uuid = botUuid(BOT1);
      const snap = await waitUntil("real quest generation", () => {
        if (!fs.existsSync(lifeDb)) throw new Error("life.db not created");
        const sets = lQuery(
          "SELECT day_key, quest_def_version, catalog_fingerprint_sha256, tax_policy_version " +
            "FROM life_daily_quest_sets WHERE player_uuid=?",
          [uuid]
        );
        if (sets.length !== 1) throw new Error(`quest sets=${sets.length}`);
        const quests = lQuery(
          "SELECT slot, tier, job_id, template_id, goal, progress, status FROM life_daily_quests " +
            "WHERE player_uuid=? ORDER BY slot",
          [uuid]
        );
        if (quests.length !== 3) throw new Error(`quests=${quests.length}`);
        const jobs = scalar("SELECT COUNT(*) AS c FROM life_job_progress WHERE player_uuid=?", [uuid]);
        if (jobs !== 7) throw new Error(`jobs=${jobs}`);
        return { sets, quests };
      }, 25_000, 500);
      const minerQuests = snap.quests.filter((q) => Number(q.job_id) === 0 && Number(q.status) === 0);
      if (minerQuests.length === 0) {
        throw new Error(
          `no ACTIVE MINER quest for ${BOT1} today: ` +
            snap.quests.map((q) => `slot${q.slot}:job${q.job_id}:${q.template_id}:${q.status}`).join(",")
        );
      }
      const target = minerQuests[0];
      ctx.note(
        `questSet day=${snap.sets[0].day_key} def=${snap.sets[0].quest_def_version} ` +
          `miner slot=${target.slot} template=${target.template_id} goal=${target.goal}`
      );
      const lines = await collectChatBurst(bot1, "/life", 900);
      const joined = lines.join("\n");
      if (/生活職コマンドの処理に失敗しました|生活職カタログ未設定のため表示できません/.test(joined)) {
        throw new Error(`${BOT1} /life error chat: ${joined.slice(0, 400)}`);
      }
      assertNoFuguLogErrors("/life");
      return `fixture=false, quests=3, MINER slot=${target.slot} goal=${target.goal} template=${target.template_id}`;
    }, 45_000);

    await ctx.step("3. 採掘 → 実 XP・依頼進捗完了・報酬 outbox CONFIRMED", async () => {
      const uuid = botUuid(BOT1);
      const quest = lQuery(
        "SELECT slot, goal, reward_minor, reward_xp FROM life_daily_quests " +
          "WHERE player_uuid=? AND job_id=0 AND status=0 ORDER BY slot LIMIT 1",
        [uuid]
      )[0];
      if (!quest) throw new Error("MINER quest disappeared");
      const goal = Number(quest.goal);

      const tool = bot1.inventory.items().find((it) => String(it.name).includes("diamond_pickaxe"));
      if (tool && (!bot1.heldItem || !String(bot1.heldItem.name).includes("diamond_pickaxe"))) {
        try {
          await bot1.equip(tool, "hand");
        } catch (err) {
          ctx.note(`equip failed: ${err.message}`);
        }
      }

      for (let i = 0; i < goal; i++) {
        await ctx.rcon.command(
          `execute in minecraft:overworld run setblock ${TARGET.x} ${TARGET.y} ${TARGET.z} minecraft:stone`
        );
        const block = await waitUntil(
          `stone at ${TARGET.x},${TARGET.y},${TARGET.z} (#${i + 1})`,
          () => {
            const b = bot1.blockAt(
              new (bot1.entity.position.constructor)(TARGET.x, TARGET.y, TARGET.z)
            );
            return b && b.name === "stone" ? b : null;
          },
          5_000,
          100
        );
        await bot1.lookAt(block.position.offset(0.5, 0.5, 0.5), true);
        const digMs = bot1.digTime(block);
        let serverAir = false;
        let lastReply = "";
        for (let attempt = 1; attempt <= 3 && !serverAir; attempt++) {
          const t0 = Date.now();
          await Promise.race([
            bot1.dig(block, true),
            new Promise((_, reject) => setTimeout(() => reject(new Error(`dig timeout #${i + 1}`)), 12_000)),
          ]);
          for (let wait = 0; wait < 10 && !serverAir; wait++) {
            await ctx.sleep(150);
            lastReply = strip(
              await ctx.rcon.command(
                `execute in minecraft:overworld if block ${TARGET.x} ${TARGET.y} ${TARGET.z} minecraft:air`
              )
            );
            serverAir = /Test passed|passed/i.test(lastReply);
          }
          if (!serverAir && attempt < 3) {
            await ctx.rcon.command(
              `execute in minecraft:overworld run setblock ${TARGET.x} ${TARGET.y} ${TARGET.z} minecraft:stone`
            );
            await ctx.sleep(350);
          }
          if (i === 0 && attempt === 1) {
            ctx.note(
              `dig#1 elapsed=${Date.now() - t0}ms digTime=${digMs} serverAir=${serverAir} reply=${lastReply.slice(0, 80)} held=${bot1.heldItem ? bot1.heldItem.name : "none"}`
            );
          }
        }
        if (!serverAir) throw new Error(`server did not break target block at dig #${i + 1}`);
        await waitUntil(
          `parent row after dig #${i + 1}`,
          () => {
            const count = scalar(
              "SELECT COUNT(*) AS c FROM life_activity_parents WHERE player_uuid=?",
              [uuid]
            );
            return count >= i + 1;
          },
          8_000,
          150
        );
      }

      const state = await waitUntil("quest completed + xp", () => {
        const q = lQuery(
          "SELECT progress, status FROM life_daily_quests WHERE player_uuid=? AND slot=?",
          [uuid, quest.slot]
        )[0];
        const job = lQuery(
          "SELECT total_xp, level FROM life_job_progress WHERE player_uuid=? AND job_id=0",
          [uuid]
        )[0];
        if (!q || Number(q.progress) !== goal || Number(q.status) !== 1) {
          throw new Error(`quest progress=${q ? q.progress : "null"} status=${q ? q.status : "null"}`);
        }
        if (!job || Number(job.total_xp) <= 0) throw new Error("job total_xp not increased");
        return { q, job };
      }, 20_000, 250);

      // Non-main Lv1 (B-284): base stone 4 XP halved to 2 XP gained per block;
      // coin payout below (300*goal) is unchanged.
      const expectedXp = 2 * goal;
      if (Number(state.job.total_xp) !== expectedXp) {
        throw new Error(`job total_xp=${state.job.total_xp} expected=${expectedXp} (stone base 4XP halved to 2XP x ${goal})`);
      }

      const outbox = await waitUntil("payout outbox all CONFIRMED", () => {
        const rows = lQuery(
          "SELECT business_id, payout_kind, status, gross_minor, net_minor, tax_delta_minor, " +
            "treasury_minor, burn_minor, attempt_count FROM life_payout_outbox " +
            "WHERE player_uuid=? AND payout_kind='LIFE_PAY' ORDER BY business_id",
          [uuid]
        );
        if (rows.length < goal) throw new Error(`LIFE_PAY outbox rows=${rows.length} (expected >= ${goal})`);
        if (!rows.every((r) => r.status === "CONFIRMED")) {
          throw new Error("outbox statuses=" + rows.map((r) => r.status).join(","));
        }
        return rows;
      }, 25_000, 500);

      const netSum = outbox.reduce((s, r) => s + Number(r.net_minor), 0);
      const grossSum = outbox.reduce((s, r) => s + Number(r.gross_minor), 0);
      const treasurySum = outbox.reduce((s, r) => s + Number(r.treasury_minor), 0);
      if (grossSum !== 300 * goal || netSum !== 300 * goal) {
        throw new Error(`outbox sums gross=${grossSum} net=${netSum} expected=${300 * goal}`);
      }
      // Slice 2A: normal (no-tax) run must not produce a treasury leg at all.
      if (treasurySum !== 0 || !outbox.every((r) => Number(r.treasury_minor) === 0)) {
        throw new Error(`LIFE_PAY treasury_minor sum=${treasurySum} expected=0 (normal no-tax run)`);
      }
      const claims = lQuery(
        "SELECT reward_branch, COUNT(*) AS c FROM life_activity_branch_claims " +
          "WHERE canonical_parent_id IN (SELECT canonical_parent_id FROM life_activity_parents WHERE player_uuid=?) " +
          "GROUP BY reward_branch",
        [uuid]
      );
      const claimMap = Object.fromEntries(claims.map((r) => [r.reward_branch, Number(r.c)]));
      for (const branch of ["COIN_PAYOUT", "JOB_XP", "QUEST_PROGRESS"]) {
        if ((claimMap[branch] || 0) < goal) {
          throw new Error(`claim branch ${branch}=${claimMap[branch] || 0} expected>=${goal}`);
        }
      }
      assertNoFuguLogErrors("mining");
      return (
        `mined ${goal} stone: jobXp=${state.job.total_xp} level=${state.job.level}, ` +
        `quest slot=${quest.slot} COMPLETED, outbox CONFIRMED ${outbox.length} rows ` +
        `gross=${grossSum} net=${netSum} treasury=0`
      );
    }, 150_000);

    await ctx.step("4. ギルド依頼受取 (FLK1 QUEST_CLAIM) → 実コイン支給・ルーンXP還元", async () => {
      const uuid = botUuid(BOT1);
      const questRow = lQuery(
        "SELECT q.slot, q.goal, q.reward_minor, q.reward_xp, q.status AS qstatus, " +
          "q.quest_slot_version, q.template_id, q.progress, s.day_key, s.quest_def_version, s.bonus_target_job, " +
          "p.state_version FROM life_daily_quests q " +
          "JOIN life_daily_quest_sets s ON s.player_uuid=q.player_uuid AND s.day_key=q.day_key " +
          "JOIN life_profiles p ON p.player_uuid=q.player_uuid " +
          "WHERE q.player_uuid=? AND q.job_id=0 AND q.status=1 ORDER BY q.slot LIMIT 1",
        [uuid]
      )[0];
      if (!questRow) throw new Error("no COMPLETED MINER quest to claim");
      if (!lifeWire.sessionGen || !lifeWire.worldGen) {
        await collectChatBurst(bot1, "/life", 900);
        await waitUntil("state page session gens", () => lifeWire.sessionGen && lifeWire.worldGen, 8_000, 150);
      }
      const requestId = `slice2bclaim-${Date.now()}`;
      const targetVersion = Number(questRow.quest_slot_version);
      const frame = buildQuestClaim(
        lifeWire.sessionGen,
        lifeWire.worldGen,
        requestId,
        Number(questRow.state_version),
        Date.now() + 30_000,
        questRow.day_key,
        Number(questRow.slot),
        Number(questRow.quest_def_version),
        targetVersion
      );
      bot1._client.write("custom_payload", { channel: "fugu:life_c2s", data: frame });
      const result = await waitUntil(
        `ActionResult ${requestId}`,
        () => lifeWire.actionResults.find((r) => r.requestId === requestId),
        15_000,
        150
      );
      if (result.outcome !== 1 || result.reasonCode !== "OK") {
        throw new Error(`claim rejected outcome=${result.outcome} reason=${result.reasonCode} latest=${result.latestVersion} expectedVersion=${questRow.state_version}`);
      }

      const acceptRows = await waitUntil("quest claim acceptance", () => {
        const rows = lQuery(
          "SELECT slot, quest_slot_version, payout_business_id FROM life_quest_claim_acceptances " +
            "WHERE player_uuid=? AND day_key=? AND slot=?",
          [uuid, questRow.day_key, questRow.slot]
        );
        return rows.length === 1 ? rows : null;
      }, 10_000, 250);

      const claimOutbox = await waitUntil("LIFE_QUEST outbox CONFIRMED", () => {
        const rows = lQuery(
          "SELECT business_id, payout_kind, status, gross_minor, net_minor, tax_delta_minor, " +
            "treasury_minor, burn_minor, attempt_count FROM life_payout_outbox " +
            "WHERE business_id=?",
          [acceptRows[0].payout_business_id]
        );
        if (rows.length !== 1) throw new Error(`LIFE_QUEST outbox rows=${rows.length}`);
        if (rows[0].status !== "CONFIRMED") throw new Error(`LIFE_QUEST status=${rows[0].status}`);
        return rows[0];
      }, 25_000, 500);

      const rewardMinor = Number(questRow.reward_minor);
      if (Number(claimOutbox.gross_minor) !== rewardMinor) {
        throw new Error(`quest payout gross=${claimOutbox.gross_minor} expected=${rewardMinor}`);
      }
      if (Number(claimOutbox.net_minor) + Number(claimOutbox.treasury_minor) + Number(claimOutbox.burn_minor) !== rewardMinor) {
        throw new Error("quest payout leg mismatch");
      }

      // Quest fixed XP (250/600/1,200) is not multiplied by main/non-main bps (B-284 unchanged).
      const expectedRuneXp = Math.floor((Number(questRow.reward_xp) * 30) / 100);
      const readLifeXpValues = () => {
        if (!fs.existsSync(combatPlayersYml)) return [];
        const yml = fs.readFileSync(combatPlayersYml, "utf8");
        return [...yml.matchAll(/life-xp:\s*(\d+)/g)].map((m) => Number(m[1]));
      };
      const baselineLifeXp = Math.max(0, ...readLifeXpValues());
      await waitUntil("FuguCombat life-xp via LifeRuneXpSpi", () => {
        const values = readLifeXpValues();
        if (!values.some((v) => v >= baselineLifeXp + expectedRuneXp)) {
          throw new Error(
            `life-xp values=${values.join(",")} baseline=${baselineLifeXp} expected>=${baselineLifeXp + expectedRuneXp}`
          );
        }
        return true;
      }, 27_000, 500);

      const finalState = lQuery(
        "SELECT q.status AS qstatus, p.state_version FROM life_daily_quests q " +
          "JOIN life_profiles p ON p.player_uuid=q.player_uuid " +
          "WHERE q.player_uuid=? AND q.day_key=? AND q.slot=?",
        [uuid, questRow.day_key, questRow.slot]
      )[0];
      assertNoFuguLogErrors("quest claim");
      return (
        `claim OK slot=${questRow.slot} payout=${claimOutbox.business_id} gross=${claimOutbox.gross_minor} ` +
        `net=${claimOutbox.net_minor} CONFIRMED; questStatus=${finalState.qstatus}; ` +
        `runeXp+${expectedRuneXp} (30% of ${questRow.reward_xp}) in FuguCombat/players.yml`
      );
    }, 120_000);

    await ctx.step("5. 受取後も /life 応答・エラーなし", async () => {
      const lines = await collectChatBurst(bot1, "/life", 900);
      const joined = lines.join("\n");
      if (/生活職コマンドの処理に失敗しました|生活職カタログ未設定のため表示できません/.test(joined)) {
        throw new Error(`${BOT1} /life error chat: ${joined.slice(0, 400)}`);
      }
      assertNoFuguLogErrors("/life after claim");
      return `${BOT1} /life ok after claim (no FuguLife log errors)`;
    }, 30_000);

    await ctx.step("6. 反ファーム: プレイヤー設置→破壊は活動記録・報酬・XP 0", async () => {
      const uuid = botUuid(BOT1);
      const countParents = () =>
        scalar("SELECT COUNT(*) AS c FROM life_activity_parents WHERE player_uuid=?", [uuid]);
      const countLifePay = () =>
        scalar(
          "SELECT COUNT(*) AS c FROM life_payout_outbox WHERE player_uuid=? AND payout_kind='LIFE_PAY'",
          [uuid]
        );
      const jobXpNow = () =>
        scalar("SELECT total_xp AS c FROM life_job_progress WHERE player_uuid=? AND job_id=0", [uuid]);
      const equipPickaxe = async () => {
        const tool = bot1.inventory.items().find((it) => String(it.name).includes("diamond_pickaxe"));
        if (tool) {
          try {
            await bot1.equip(tool, "hand");
          } catch (err) {
            ctx.note(`equip pickaxe failed: ${err.message}`);
          }
        }
      };

      // Baseline BEFORE any anti-farm manipulation (after claim flow).
      await ctx.rcon.command(`tp ${BOT1} 50000.5 151 50000.5 0 0`);
      await ctx.sleep(500);
      const baseParents = countParents();
      const baseLifePay = countLifePay();
      const baseXp = jobXpNow();
      if (baseParents === null || baseLifePay === null || baseXp === null) {
        throw new Error(`anti-farm baseline missing parents=${baseParents} LIFE_PAY=${baseLifePay} jobXp=${baseXp}`);
      }
      ctx.note(`anti-farm baseline parents=${baseParents} LIFE_PAY=${baseLifePay} jobXp=${baseXp}`);

      // Clear the place target server-side (setblock air fires no BlockPlace/BlockBreak),
      // then hand the bot real stone blocks to place in survival.
      await ctx.rcon.command(
        `execute in minecraft:overworld run setblock ${PLACED.x} ${PLACED.y} ${PLACED.z} minecraft:air`
      );
      await ctx.rcon.command(`give ${BOT1} minecraft:stone 4`);
      await waitUntil(
        "stone in inventory for placement",
        () => bot1.inventory.items().some((it) => it.name === "stone"),
        8_000,
        200
      );

      // Player-place the stone on top of the arena floor block (BlockPlaceEvent route,
      // so the placed-block marker is really written). placeBlock is tried first; if the
      // server never confirms the block (mineflayer numeric-hand packets are rejected by
      // Via on this stack), fall back to a raw block_place packet like combat-reborn-p1.
      let placedOnce = false;
      let placeSeq = 0;
      for (let attempt = 1; attempt <= 3 && !placedOnce; attempt++) {
        await ctx.rcon.command(`tp ${BOT1} 50000.5 151 50000.5 0 0`);
        await ctx.sleep(400);
        const stoneItem = bot1.inventory.items().find((it) => it.name === "stone");
        if (!stoneItem) throw new Error("no stone item to place (anti-farm setup broken)");
        await bot1.equip(stoneItem, "hand");
        await ctx.sleep(250);
        const floorBlock = bot1.blockAt(vec3(bot1, PLACED_FLOOR.x, PLACED_FLOOR.y, PLACED_FLOOR.z));
        if (!floorBlock || floorBlock.name !== "stone") {
          ctx.note(
            `place attempt ${attempt}: floor block at ${PLACED_FLOOR.x},${PLACED_FLOOR.y},${PLACED_FLOOR.z} is ${
              floorBlock ? floorBlock.name : "null"
            } (arena broken)`
          );
          await ctx.sleep(400);
          continue;
        }
        await bot1.lookAt(vec3(bot1, PLACED.x + 0.5, PLACED.y + 0.5, PLACED.z + 0.5), true);
        try {
          await bot1.placeBlock(floorBlock, vec3(bot1, 0, 1, 0));
        } catch (err) {
          ctx.note(
            `placeBlock attempt ${attempt} failed: ${String(err && err.message ? err.message : err).slice(0, 160)}`
          );
        }
        placedOnce = await serverBlockIs(PLACED, "stone", 1_200);
        if (!placedOnce) {
          try {
            placeSeq += 1;
            bot1._client.write("block_place", {
              hand: "main_hand",
              location: floorBlock.position,
              direction: 1,
              cursorX: 0.5,
              cursorY: 1.0,
              cursorZ: 0.5,
              insideBlock: false,
              worldBorderHit: false,
              sequence: placeSeq,
            });
            ctx.note(`raw block_place fallback attempt ${attempt} seq=${placeSeq}`);
          } catch (err) {
            ctx.note(`raw block_place attempt ${attempt} failed: ${err.message}`);
          }
          placedOnce = await serverBlockIs(PLACED, "stone", 1_500);
        }
        ctx.note(`placed attempt ${attempt}: serverStone=${placedOnce}`);
        if (!placedOnce) {
          // Reset server-side before retrying (never re-setblock a stone here: that
          // would turn the target natural and invalidate the anti-farm proof).
          await ctx.rcon.command(
            `execute in minecraft:overworld run setblock ${PLACED.x} ${PLACED.y} ${PLACED.z} minecraft:air`
          );
          await ctx.sleep(300);
        }
      }
      if (!placedOnce) {
        throw new Error(
          `bot could not player-place stone at ${PLACED.x},${PLACED.y},${PLACED.z} (BlockPlaceEvent route not proven)`
        );
      }

      // Break the player-placed stone with the pickaxe; server must confirm air.
      await equipPickaxe();
      await ctx.sleep(300);
      let dugPlaced = false;
      for (let attempt = 1; attempt <= 3 && !dugPlaced; attempt++) {
        const block = bot1.blockAt(vec3(bot1, PLACED.x, PLACED.y, PLACED.z));
        if (!block || block.name !== "stone") {
          ctx.note(
            `dig placed attempt ${attempt}: client block at target=${block ? block.name : "null"}`
          );
          await ctx.sleep(400);
          continue;
        }
        await bot1.lookAt(block.position.offset(0.5, 0.5, 0.5), true);
        try {
          await Promise.race([
            bot1.dig(block, true),
            new Promise((_, reject) =>
              setTimeout(() => reject(new Error(`dig placed timeout attempt ${attempt}`)), 12_000)
            ),
          ]);
        } catch (err) {
          ctx.note(`dig placed attempt ${attempt} failed: ${err.message}`);
        }
        dugPlaced = await serverBlockIs(PLACED, "air", 1_500);
        ctx.note(`dig placed attempt ${attempt}: serverAir=${dugPlaced}`);
      }
      if (!dugPlaced) {
        throw new Error(
          `server did not break player-placed stone at ${PLACED.x},${PLACED.y},${PLACED.z}`
        );
      }
      // Grace period for async DB recording / outbox send before asserting zero growth.
      await ctx.sleep(3_000);

      const afterParents = countParents();
      const afterLifePay = countLifePay();
      const afterXp = jobXpNow();
      if (afterParents !== baseParents) {
        throw new Error(
          `anti-farm violated: life_activity_parents ${baseParents} -> ${afterParents} (player-placed stone mined as activity)`
        );
      }
      if (afterLifePay !== baseLifePay) {
        throw new Error(
          `anti-farm violated: LIFE_PAY outbox ${baseLifePay} -> ${afterLifePay} (reward for player-placed stone)`
        );
      }
      if (afterXp !== baseXp) {
        throw new Error(
          `anti-farm violated: job total_xp ${baseXp} -> ${afterXp} (XP for player-placed stone)`
        );
      }
      ctx.note(
        `anti-farm ok: placed=${PLACED.x},${PLACED.y},${PLACED.z} dug, parents=${baseParents}->${afterParents} LIFE_PAY=${baseLifePay}->${afterLifePay} jobXp=${baseXp}->${afterXp}`
      );

      // Guard against over-blocking: a natural (server-setblock) stone must STILL be
      // recorded right after the anti-farm proof (parent +1, XP +2 non-main halved,
      // LIFE_PAY CONFIRMED).
      await equipPickaxe();
      await ctx.rcon.command(
        `execute in minecraft:overworld run setblock ${TARGET.x} ${TARGET.y} ${TARGET.z} minecraft:stone`
      );
      const naturalBlock = await waitUntil(
        `natural stone at ${TARGET.x},${TARGET.y},${TARGET.z} (post anti-farm)`,
        () => {
          const b = bot1.blockAt(vec3(bot1, TARGET.x, TARGET.y, TARGET.z));
          return b && b.name === "stone" ? b : null;
        },
        5_000,
        100
      );
      await bot1.lookAt(naturalBlock.position.offset(0.5, 0.5, 0.5), true);
      let dugNatural = false;
      for (let attempt = 1; attempt <= 3 && !dugNatural; attempt++) {
        const block = bot1.blockAt(vec3(bot1, TARGET.x, TARGET.y, TARGET.z));
        if (!block || block.name !== "stone") {
          await ctx.sleep(300);
          continue;
        }
        await bot1.lookAt(block.position.offset(0.5, 0.5, 0.5), true);
        try {
          await Promise.race([
            bot1.dig(block, true),
            new Promise((_, reject) =>
              setTimeout(() => reject(new Error(`dig natural timeout attempt ${attempt}`)), 12_000)
            ),
          ]);
        } catch (err) {
          ctx.note(`dig natural attempt ${attempt} failed: ${err.message}`);
        }
        dugNatural = await serverBlockIs(TARGET, "air", 1_500);
        if (!dugNatural && attempt < 3) {
          await ctx.rcon.command(
            `execute in minecraft:overworld run setblock ${TARGET.x} ${TARGET.y} ${TARGET.z} minecraft:stone`
          );
          await ctx.sleep(350);
        }
      }
      if (!dugNatural) {
        throw new Error(
          `server did not break natural stone at ${TARGET.x},${TARGET.y},${TARGET.z} (post anti-farm)`
        );
      }
      await waitUntil(
        "parent row after post anti-farm natural dig",
        () => countParents() >= baseParents + 1,
        8_000,
        150
      );
      const natParents = countParents();
      const natXp = jobXpNow();
      if (natParents !== baseParents + 1) {
        throw new Error(
          `natural dig after anti-farm: parents=${natParents} expected=${baseParents + 1} (over-blocking?)`
        );
      }
      if (natXp !== baseXp + 2) {
        throw new Error(
          `natural dig after anti-farm: jobXp=${natXp} expected=${baseXp + 2} (over-blocking? non-main stone base 4XP halved to 2XP)`
        );
      }
      await waitUntil("LIFE_PAY after natural dig CONFIRMED", () => {
        const rows = lQuery(
          "SELECT status FROM life_payout_outbox WHERE player_uuid=? AND payout_kind='LIFE_PAY'",
          [uuid]
        );
        if (rows.length !== baseLifePay + 1) {
          throw new Error(`LIFE_PAY rows=${rows.length} expected=${baseLifePay + 1}`);
        }
        if (!rows.every((r) => r.status === "CONFIRMED")) {
          throw new Error("LIFE_PAY statuses=" + rows.map((r) => r.status).join(","));
        }
        return rows;
      }, 25_000, 500);
      assertNoFuguLogErrors("anti-farm");
      return (
        `player-placed stone at ${PLACED.x},${PLACED.y},${PLACED.z} placed+broken with ` +
        `parents ${baseParents}->${afterParents}, LIFE_PAY ${baseLifePay}->${afterLifePay}, jobXp ${baseXp}->${afterXp}; ` +
        `then natural stone at ${TARGET.x},${TARGET.y},${TARGET.z} still recorded ` +
        `(parents=${natParents} jobXp=${natXp}, LIFE_PAY CONFIRMED)`
      );
    }, 180_000);

    await ctx.step("7. 国庫脚の非発火確認 (treasury_minor=0 通常回・全行 CONFIRMED)", async () => {
      const uuid = botUuid(BOT1);
      // All rows must settle CONFIRMED first (net leg only on this run). Bonus rows, if
      // any were generated after the quest claim CONFIRMED, dispatch on the next cycle
      // and are included here by the wait.
      const rows = await waitUntil("all outbox rows CONFIRMED", () => {
        const r = lQuery(
          "SELECT business_id, payout_kind, status, gross_minor, net_minor, tax_delta_minor, " +
            "treasury_minor, burn_minor FROM life_payout_outbox WHERE player_uuid=? ORDER BY business_id",
          [uuid]
        );
        if (r.length === 0) throw new Error("no outbox rows for player");
        if (!r.every((row) => row.status === "CONFIRMED")) {
          throw new Error(
            "outbox statuses=" + r.map((row) => `${row.payout_kind}:${row.status}`).join(",")
          );
        }
        return r;
      }, 25_000, 500);

      const treasuryRows = rows.filter((r) => Number(r.treasury_minor) !== 0);
      if (treasuryRows.length > 0) {
        throw new Error(
          `treasury_minor<>0 rows=${treasuryRows.length} (normal run must not fire the treasury leg): ` +
            treasuryRows.map((r) => `${r.payout_kind}:${r.treasury_minor}`).join(",")
        );
      }
      const taxCount = scalar(
        "SELECT COUNT(*) AS c FROM life_payout_outbox WHERE player_uuid=? AND treasury_minor <> 0",
        [uuid]
      );
      if (taxCount !== 0) throw new Error(`outbox treasury_minor<>0 count=${taxCount} expected=0`);
      const unconfirmed = scalar(
        "SELECT COUNT(*) AS c FROM life_payout_outbox WHERE player_uuid=? AND status <> 'CONFIRMED'",
        [uuid]
      );
      if (unconfirmed !== 0) throw new Error(`outbox non-CONFIRMED count=${unconfirmed} expected=0`);
      assertNoFuguLogErrors("treasury non-fire");
      // NOTE: Core-ledger probing (fugu_life_tax_treasury postings) is intentionally not
      // done here — the Core DB path/schema is not known to this harness. Evidence is
      // outbox treasury_minor=0 + all CONFIRMED; gateway non-call on treasury==0 is
      // covered by unit tests (BukkitLifeCurrencyGateway treasury short-circuit).
      return (
        `outbox rows=${rows.length} all CONFIRMED, treasury_minor=0 on every row ` +
        `(net leg only; fugu_life_tax_treasury non-call covered by unit tests)`
      );
    }, 60_000);

    await ctx.step("8. 精錬の実報酬 (miner_smelt 6C/4XP + ルーンXP還元1)", async () => {
      const uuid = botUuid(BOT1);
      // Baselines BEFORE the take-out click: MINER behaves as non-main Lv1 (Slice 2A
      // measured main_bps=10000), so the reservations must be 600 minor / 4 XP / rune 1
      // (B-284: base 8 XP halved for non-main; coin 600 unchanged).
      // Expectations are read from this parent's branch reservations (authoritative even
      // if main_bps were 12000); the canonical 600/4/1 values are asserted for 10000/Lv1.
      const baseMinerXp = scalar(
        "SELECT total_xp AS c FROM life_job_progress WHERE player_uuid=? AND job_id=0",
        [uuid]
      );
      if (baseMinerXp === null) throw new Error("MINER job progress missing at smelt baseline");
      const baseSmeltParentIds = new Set(
        lQuery(
          "SELECT canonical_parent_id FROM life_activity_parents WHERE player_uuid=? AND action_key='miner_smelt'",
          [uuid]
        ).map((r) => r.canonical_parent_id)
      );
      const baseLifePayIds = new Set(
        lQuery(
          "SELECT business_id FROM life_payout_outbox WHERE player_uuid=? AND payout_kind='LIFE_PAY'",
          [uuid]
        ).map((r) => r.business_id)
      );
      const baseLifeXp = maxLifeXp();
      ctx.note(
        `smelt baseline minerXp=${baseMinerXp} lifeXpMax=${baseLifeXp} smeltParents=${baseSmeltParentIds.size}`
      );

      const baseIngot = countInv("iron_ingot");
      try {
        await ctx.rcon.command(
          `setblock ${FURNACE_POS.x} ${FURNACE_POS.y} ${FURNACE_POS.z} minecraft:furnace`
        );
        await ctx.rcon.command(`give ${BOT1} minecraft:raw_iron 1`);
        await ctx.rcon.command(`give ${BOT1} minecraft:coal 1`);
        await waitUntil(
          "raw_iron+coal in inventory",
          () =>
            bot1.inventory.items().some((it) => it.name === "raw_iron") &&
            bot1.inventory.items().some((it) => it.name === "coal"),
          8_000,
          200
        );
        await openContainerWindow({
          blockPos: FURNACE_POS,
          standPos: { x: 50000.5, y: 151, z: 49997.5 },
          expectedNames: ["furnace"],
          topSize: 3,
          label: "furnace",
        });
        const inputSlot = await insertItemIntoContainer({
          label: "raw_iron -> furnace input",
          playerMatches: (it) => it.name === "raw_iron",
          topMatches: (it) => it.name === "raw_iron",
          acceptableTopSlots: [0],
          preferredTopSlot: 0,
          topSize: 3,
        });
        ctx.note(`furnace input slot${inputSlot}=${itemSig(winSlots()[inputSlot])}`);
        // Vanilla burns the coal on insertion (raw_iron already in the input slot),
        // so slot 1 reads empty right after the click: accept that as placed.
        const fuelSlot = await insertItemIntoContainer({
          label: "coal -> furnace fuel",
          playerMatches: (it) => it.name === "coal",
          topMatches: (it) => it.name === "coal",
          acceptableTopSlots: [1],
          preferredTopSlot: 1,
          topSize: 3,
          acceptConsumedFuel: true,
        });
        ctx.note(`furnace fuel slot${fuelSlot}=${itemSig(winSlots()[fuelSlot])} window=[${slotDump(0)}]`);
        assertCursorEmpty("furnace insert");

        // Smelting takes ~10s for one raw iron; poll the result slot (rawSlot 2).
        await waitUntil(
          "iron_ingot in furnace result slot",
          () => {
            const it = winSlots()[2];
            return it && it.name === "iron_ingot" ? it : null;
          },
          30_000,
          1_000
        );
        // Manual take-out: shift-click the result slot (InventoryClickEvent rawSlot=2).
        await bot1.clickWindow(2, 0, 1);
        await ctx.sleep(300);
        // While a container window is open, bot.inventory.items() is NOT synced from
        // the container's player slots (the server-side take-out is already done and
        // the window mirror empties, but the inventory mirror stays stale), so the
        // inventory count only becomes reliable after closing the window. Observe
        // the window mirror first (diagnostics only), then close and verify strict.
        const slotEmptied = await waitUntil(
          "furnace result slot emptied in window mirror",
          () => !winSlots()[2],
          3_000,
          200
        )
          .then(() => true)
          .catch(() => false);
        const preCloseDump = slotDump(0);
        const preCloseInv = countInv("iron_ingot");
        closeBotWindow();
        await ctx.sleep(400);
        await waitUntil(
          "iron_ingot in inventory after closing window",
          () => {
            const n = countInv("iron_ingot");
            if (n < baseIngot + 1) {
              throw new Error(
                `iron_ingot count=${n} expected>=${baseIngot + 1} slotEmptied=${slotEmptied} ` +
                  `preCloseWindow=[${preCloseDump}] preCloseInv=${preCloseInv} inv=[${invDump()}] ` +
                  `(shift-click take-out did not deliver the ingot)`
              );
            }
            return true;
          },
          8_000,
          200
        );
        ctx.note(
          `furnace result taken: slotEmptied=${slotEmptied} preClose=[${preCloseDump}] ` +
            `iron_ingot=${countInv("iron_ingot")} inv=[${invDump()}]`
        );
      } finally {
        closeBotWindow();
      }
      await ctx.sleep(400);

      const verified = await waitUntil("smelt activity rewards", () => {
        const parents = lQuery(
          "SELECT canonical_parent_id, operation_id, job_id, action_key, count, main_bps, lv_start " +
            "FROM life_activity_parents WHERE player_uuid=? AND action_key='miner_smelt' AND job_id=0 AND count=1",
          [uuid]
        ).filter((r) => !baseSmeltParentIds.has(r.canonical_parent_id));
        if (parents.length !== 1) throw new Error(`new miner_smelt parents=${parents.length} expected=1`);
        const parent = parents[0];
        const reservations = Object.fromEntries(
          lQuery(
            "SELECT reward_branch, reserved_payout_minor, reserved_gained_xp, reserved_rune_xp " +
              "FROM life_activity_branch_reservations WHERE canonical_parent_id=?",
            [parent.canonical_parent_id]
          ).map((r) => [r.reward_branch, r])
        );
        const expectedGross = reservations.COIN_PAYOUT
          ? Number(reservations.COIN_PAYOUT.reserved_payout_minor)
          : 600;
        const expectedXp = reservations.JOB_XP ? Number(reservations.JOB_XP.reserved_gained_xp) : 4;
        const expectedRune = reservations.RUNE_XP ? Number(reservations.RUNE_XP.reserved_rune_xp) : 1;
        if (Number(parent.main_bps) === 10000 && Number(parent.lv_start) === 1) {
          if (expectedGross !== 600 || expectedXp !== 4 || expectedRune !== 1) {
            throw new Error(
              `non-main Lv1 smelt reservations gross=${expectedGross} xp=${expectedXp} rune=${expectedRune} expected 600/4/1 (base 8XP halved)`
            );
          }
        }
        const claims = lQuery(
          "SELECT reward_branch FROM life_activity_branch_claims WHERE canonical_parent_id=?",
          [parent.canonical_parent_id]
        ).map((r) => r.reward_branch);
        for (const branch of ["JOB_XP", "COIN_PAYOUT", "RUNE_XP"]) {
          if (!claims.includes(branch)) throw new Error(`smelt claims=${claims.join(",")} missing ${branch}`);
        }
        // QUEST_PROGRESS is optional here (no ACTIVE MINER quest remains after the claim).
        // Primary join: LifeActivityService writes source_event_id = canon + ":COIN_PAYOUT"
        // for the LIFE_PAY row, so match that exact value (the new-business-id filter
        // below remains only as a fallback).
        let outbox = lQuery(
          "SELECT business_id, payout_kind, status, gross_minor, net_minor, tax_delta_minor, " +
            "treasury_minor, burn_minor, source_event_id FROM life_payout_outbox " +
            "WHERE player_uuid=? AND payout_kind='LIFE_PAY' AND source_event_id=?",
          [uuid, `${parent.canonical_parent_id}:COIN_PAYOUT`]
        );
        if (outbox.length === 0) {
          outbox = lQuery(
            "SELECT business_id, payout_kind, status, gross_minor, net_minor, tax_delta_minor, " +
              "treasury_minor, burn_minor, source_event_id FROM life_payout_outbox " +
              "WHERE player_uuid=? AND payout_kind='LIFE_PAY'",
            [uuid]
          ).filter((r) => !baseLifePayIds.has(r.business_id) && Number(r.gross_minor) === expectedGross);
        }
        if (outbox.length !== 1) throw new Error(`smelt LIFE_PAY rows=${outbox.length} expected=1`);
        const row = outbox[0];
        if (row.status !== "CONFIRMED") throw new Error(`smelt outbox status=${row.status}`);
        if (
          Number(row.gross_minor) !== expectedGross ||
          Number(row.net_minor) !== expectedGross ||
          Number(row.treasury_minor) !== 0 ||
          Number(row.burn_minor) !== 0
        ) {
          throw new Error(
            `smelt outbox gross=${row.gross_minor} net=${row.net_minor} expected=${expectedGross} ` +
              `treasury=${row.treasury_minor} burn=${row.burn_minor}`
          );
        }
        const minerXp = scalar(
          "SELECT total_xp AS c FROM life_job_progress WHERE player_uuid=? AND job_id=0",
          [uuid]
        );
        if (minerXp !== baseMinerXp + expectedXp) {
          throw new Error(`MINER total_xp=${minerXp} expected=${baseMinerXp}+${expectedXp}`);
        }
        return { parent, claims, row, expectedGross, expectedXp, expectedRune, minerXp };
      }, 25_000, 500);

      await waitUntil(
        "smelt rune life-xp via LifeRuneXpSpi",
        () => {
          // Same some() form as Slice 2A step 4: any players.yml entry reaching
          // baseline+expected satisfies the check (no max-only dependency).
          const values = lifeXpValues();
          if (!values.some((v) => v >= baseLifeXp + verified.expectedRune)) {
            throw new Error(
              `life-xp values=${values.join(",")} baseline=${baseLifeXp} expected some>=${baseLifeXp + verified.expectedRune}`
            );
          }
          return true;
        },
        27_000,
        500
      );

      assertNoFuguLogErrors("smelting");
      return (
        `smelt via manual clicks at ${FURNACE_POS.x},${FURNACE_POS.y},${FURNACE_POS.z}: ` +
        `parent=${verified.parent.canonical_parent_id.slice(0, 12)} op=${verified.parent.operation_id} ` +
        `main_bps=${verified.parent.main_bps} lv=${verified.parent.lv_start} claims=${verified.claims.join(",")}, ` +
        `LIFE_PAY ${verified.row.business_id} CONFIRMED gross=${verified.row.gross_minor} net=${verified.row.net_minor} treasury=0, ` +
        `MINER xp ${baseMinerXp}->${verified.minerXp} (+${verified.expectedXp}), ` +
        `rune life-xp >= +${verified.expectedRune} in FuguCombat/players.yml, iron_ingot in inventory`
      );
    }, 180_000);

    await ctx.step("9. 醸造の実報酬 (alch_brew 18C/12XP + ルーンXP還元3・依頼進捗はACTIVE時のみ検証)", async () => {
      const uuid = botUuid(BOT1);
      const baseAlchXp = scalar(
        "SELECT total_xp AS c FROM life_job_progress WHERE player_uuid=? AND job_id=4",
        [uuid]
      );
      if (baseAlchXp === null) throw new Error("ALCHEMIST job progress missing at brew baseline");
      const baseBrewParentIds = new Set(
        lQuery(
          "SELECT canonical_parent_id FROM life_activity_parents WHERE player_uuid=? AND action_key='alch_brew'",
          [uuid]
        ).map((r) => r.canonical_parent_id)
      );
      const baseLifePayIds = new Set(
        lQuery(
          "SELECT business_id FROM life_payout_outbox WHERE player_uuid=? AND payout_kind='LIFE_PAY'",
          [uuid]
        ).map((r) => r.business_id)
      );
      const baseLifeXp = maxLifeXp();
      // The daily draw decides whether an ACTIVE ALCHEMIST quest exists today
      // (02:00 JST rollover etc.), so quest-progress verification is CONDITIONAL:
      // only when an ACTIVE ALCHEMIST quest exists at baseline do we assert the
      // QUEST_PROGRESS claim and progress +1 below. With none, that part is
      // skipped with a note and must not fail the step; the brew reward checks
      // (parent, JOB_XP/COIN_PAYOUT/RUNE_XP claims, outbox, ALCHEMIST XP,
      // rune XP, potion in inventory) always run.
      const alchQuests = lQuery(
        "SELECT slot, template_id, goal, progress, status FROM life_daily_quests " +
          "WHERE player_uuid=? AND job_id=4 AND status=0 ORDER BY slot",
        [uuid]
      );
      const alchQuest = alchQuests.length > 0 ? alchQuests[0] : null;
      const baseQuestProgress = alchQuest ? Number(alchQuest.progress) : null;
      if (alchQuest) {
        ctx.note(
          `brew baseline alchXp=${baseAlchXp} lifeXpMax=${baseLifeXp} brewParents=${baseBrewParentIds.size} ` +
            `alchQuest slot=${alchQuest.slot} template=${alchQuest.template_id} progress=${baseQuestProgress}/${alchQuest.goal}`
        );
      } else {
        ctx.note(`no ACTIVE ALCHEMIST quest; quest-progress assertion skipped (job=4)`);
        ctx.note(
          `brew baseline alchXp=${baseAlchXp} lifeXpMax=${baseLifeXp} brewParents=${baseBrewParentIds.size} alchQuests=0`
        );
      }

      let bottleSlot = 0;
      let waterSig = "";
      // Potion baseline with the window closed (inventory mirror synced), BEFORE
      // giving the water bottle. Water and brewed bottles share the item name
      // "potion", so the post-take check compares against this baseline after
      // closing the brewing window (see take-out below).
      const basePotionBeforeGive = countInv("potion");
      try {
        ctx.note(`brew potion baseline (pre-give, window closed) potions=${basePotionBeforeGive} inv=[${invDump()}]`);
        await ctx.rcon.command(
          `setblock ${BREW_POS.x} ${BREW_POS.y} ${BREW_POS.z} minecraft:brewing_stand`
        );
        await ctx.rcon.command(
          `give ${BOT1} minecraft:potion[minecraft:potion_contents={potion:"minecraft:water"}] 1`
        );
        await ctx.rcon.command(`give ${BOT1} minecraft:nether_wart 1`);
        await ctx.rcon.command(`give ${BOT1} minecraft:blaze_powder 1`);
        await waitUntil(
          "water bottle+nether_wart+blaze_powder in inventory",
          () =>
            bot1.inventory.items().some((it) => it.name === "potion") &&
            bot1.inventory.items().some((it) => it.name === "nether_wart") &&
            bot1.inventory.items().some((it) => it.name === "blaze_powder"),
          8_000,
          200
        );
        await openContainerWindow({
          blockPos: BREW_POS,
          standPos: { x: 50001.5, y: 151, z: 49997.5 },
          expectedNames: ["brewing_stand"],
          topSize: 5,
          label: "brewing stand",
        });
        bottleSlot = await insertItemIntoContainer({
          label: "water bottle -> brewing bottle slot",
          playerMatches: (it) => it.name === "potion",
          topMatches: (it) => it.name === "potion",
          acceptableTopSlots: [0, 1, 2],
          preferredTopSlot: 0,
          topSize: 5,
        });
        waterSig = itemSig(winSlots()[bottleSlot]);
        ctx.note(`brew bottle slot${bottleSlot}=${waterSig}`);
        await insertItemIntoContainer({
          label: "nether_wart -> brewing ingredient",
          playerMatches: (it) => it.name === "nether_wart",
          topMatches: (it) => it.name === "nether_wart",
          acceptableTopSlots: [3],
          preferredTopSlot: 3,
          topSize: 5,
        });
        // Fuel last: vanilla brewing starts once bottles + ingredient + fuel are present,
        // and consumes the blaze_powder on start, so slot 4 may read empty immediately.
        await insertItemIntoContainer({
          label: "blaze_powder -> brewing fuel",
          playerMatches: (it) => it.name === "blaze_powder",
          topMatches: (it) => it.name === "blaze_powder",
          acceptableTopSlots: [4],
          preferredTopSlot: 4,
          topSize: 5,
          acceptConsumedFuel: true,
        });
        ctx.note(`brew inputs placed: window=[${slotDump(0)}]`);
        assertCursorEmpty("brewing insert");

        // Vanilla brew time is ~20s; then confirm the bottle became a non-water potion
        // (server block data shows the awkward potion, window signature changes too).
        await ctx.sleep(22_000);
        await waitUntil(
          "brewing complete (awkward potion)",
          async () => {
            const data = await blockDataText(BREW_POS);
            const it = winSlots()[bottleSlot];
            const changed = Boolean(it && it.name === "potion" && itemSig(it) !== waterSig);
            if (/awkward/.test(data) || changed) {
              return { data: data.slice(0, 200), sig: itemSig(it) };
            }
            throw new Error(
              `not brewed yet slot${bottleSlot}=${itemSig(it)} waterSig=${waterSig} data=${data.slice(0, 200)}`
            );
          },
          30_000,
          1_000
        );
        // Manual take-out of the brewed bottle (shift-click on its bottle slot).
        // Same mirror caveat as Step 8: bot.inventory.items() does not sync from the
        // open brewing window's player slots, so verify the inventory only after
        // closing. The delta is against the pre-give baseline (window closed then),
        // because the water bottle (also named "potion") left the inventory when it
        // was placed into the stand, so post-take count must exceed that baseline.
        await bot1.clickWindow(bottleSlot, 0, 1);
        await ctx.sleep(300);
        const slotEmptied = await waitUntil(
          "brewing bottle slot emptied in window mirror",
          () => !winSlots()[bottleSlot],
          3_000,
          200
        )
          .then(() => true)
          .catch(() => false);
        const preCloseDump = slotDump(0);
        const preCloseInv = countInv("potion");
        closeBotWindow();
        await ctx.sleep(400);
        await waitUntil(
          "brewed potion in inventory after closing window",
          () => {
            const n = countInv("potion");
            if (n < basePotionBeforeGive + 1) {
              throw new Error(
                `potion count=${n} expected>=${basePotionBeforeGive + 1} slotEmptied=${slotEmptied} bottleSlot=${bottleSlot} ` +
                  `preCloseWindow=[${preCloseDump}] preCloseInv=${preCloseInv} inv=[${invDump()}] ` +
                  `(shift-click take-out did not deliver the brewed potion)`
              );
            }
            return true;
          },
          8_000,
          200
        );
        ctx.note(
          `brewed potion taken: slotEmptied=${slotEmptied} preClose=[${preCloseDump}] ` +
            `potions=${countInv("potion")} inv=[${invDump()}]`
        );
      } finally {
        closeBotWindow();
      }
      await ctx.sleep(400);

      const verified = await waitUntil("brew activity rewards", () => {
        const parents = lQuery(
          "SELECT canonical_parent_id, operation_id, job_id, action_key, count, main_bps, lv_start " +
            "FROM life_activity_parents WHERE player_uuid=? AND action_key='alch_brew' AND job_id=4 " +
            "AND count>=1 AND count<=3",
          [uuid]
        ).filter((r) => !baseBrewParentIds.has(r.canonical_parent_id));
        if (parents.length !== 1) throw new Error(`new alch_brew parents=${parents.length} expected=1`);
        const parent = parents[0];
        const brewCount = Number(parent.count);
        if (!(brewCount >= 1 && brewCount <= 3)) {
          throw new Error(`alch_brew parent count=${parent.count} outside 1..3`);
        }
        const reservations = Object.fromEntries(
          lQuery(
            "SELECT reward_branch, reserved_payout_minor, reserved_gained_xp, reserved_rune_xp " +
              "FROM life_activity_branch_reservations WHERE canonical_parent_id=?",
            [parent.canonical_parent_id]
          ).map((r) => [r.reward_branch, r])
        );
        const expectedGross = reservations.COIN_PAYOUT
          ? Number(reservations.COIN_PAYOUT.reserved_payout_minor)
          : 1800 * brewCount;
        // Non-main Lv1 (B-284): base 24 XP/bottle halved to gained 12 XP/bottle;
        // rune = floor(gained * 30 / 100). Coin 1800/bottle unchanged.
        const expectedXp = reservations.JOB_XP ? Number(reservations.JOB_XP.reserved_gained_xp) : 12 * brewCount;
        const expectedRune = reservations.RUNE_XP
          ? Number(reservations.RUNE_XP.reserved_rune_xp)
          : Math.floor((12 * brewCount * 30) / 100);
        if (Number(parent.main_bps) === 10000 && Number(parent.lv_start) === 1) {
          const canonicalGross = 1800 * brewCount;
          const canonicalXp = 12 * brewCount;
          const canonicalRune = Math.floor((12 * brewCount * 30) / 100);
          if (expectedGross !== canonicalGross || expectedXp !== canonicalXp || expectedRune !== canonicalRune) {
            throw new Error(
              `non-main Lv1 brew reservations gross=${expectedGross} xp=${expectedXp} rune=${expectedRune} ` +
                `expected ${canonicalGross}/${canonicalXp}/${canonicalRune} (count=${brewCount})`
            );
          }
        }
        const claims = lQuery(
          "SELECT reward_branch FROM life_activity_branch_claims WHERE canonical_parent_id=?",
          [parent.canonical_parent_id]
        ).map((r) => r.reward_branch);
        // QUEST_PROGRESS only when an ACTIVE ALCHEMIST quest existed at baseline.
        const requiredBranches = alchQuest
          ? ["JOB_XP", "COIN_PAYOUT", "QUEST_PROGRESS", "RUNE_XP"]
          : ["JOB_XP", "COIN_PAYOUT", "RUNE_XP"];
        for (const branch of requiredBranches) {
          if (!claims.includes(branch)) throw new Error(`brew claims=${claims.join(",")} missing ${branch}`);
        }
        // Primary join: source_event_id = canon + ":COIN_PAYOUT" (LifeActivityService).
        let outbox = lQuery(
          "SELECT business_id, payout_kind, status, gross_minor, net_minor, tax_delta_minor, " +
            "treasury_minor, burn_minor, source_event_id FROM life_payout_outbox " +
            "WHERE player_uuid=? AND payout_kind='LIFE_PAY' AND source_event_id=?",
          [uuid, `${parent.canonical_parent_id}:COIN_PAYOUT`]
        );
        if (outbox.length === 0) {
          outbox = lQuery(
            "SELECT business_id, payout_kind, status, gross_minor, net_minor, tax_delta_minor, " +
              "treasury_minor, burn_minor, source_event_id FROM life_payout_outbox " +
              "WHERE player_uuid=? AND payout_kind='LIFE_PAY'",
            [uuid]
          ).filter((r) => !baseLifePayIds.has(r.business_id) && Number(r.gross_minor) === expectedGross);
        }
        if (outbox.length !== 1) throw new Error(`brew LIFE_PAY rows=${outbox.length} expected=1`);
        const row = outbox[0];
        if (row.status !== "CONFIRMED") throw new Error(`brew outbox status=${row.status}`);
        if (
          Number(row.gross_minor) !== expectedGross ||
          Number(row.net_minor) !== expectedGross ||
          Number(row.treasury_minor) !== 0 ||
          Number(row.burn_minor) !== 0
        ) {
          throw new Error(
            `brew outbox gross=${row.gross_minor} net=${row.net_minor} expected=${expectedGross} ` +
              `treasury=${row.treasury_minor} burn=${row.burn_minor}`
          );
        }
        const alchXp = scalar(
          "SELECT total_xp AS c FROM life_job_progress WHERE player_uuid=? AND job_id=4",
          [uuid]
        );
        if (alchXp !== baseAlchXp + expectedXp) {
          throw new Error(`ALCHEMIST total_xp=${alchXp} expected=${baseAlchXp}+${expectedXp}`);
        }
        // Quest progress +1 (status stays 0) is asserted only when an ACTIVE
        // ALCHEMIST quest existed at baseline; otherwise skipped by design.
        let questNow = null;
        if (alchQuest) {
          questNow = lQuery(
            "SELECT progress, status, goal FROM life_daily_quests WHERE player_uuid=? AND slot=?",
            [uuid, alchQuest.slot]
          )[0];
          if (!questNow) throw new Error("ALCHEMIST quest disappeared after brew");
          if (Number(questNow.progress) !== baseQuestProgress + 1 || Number(questNow.status) !== 0) {
            throw new Error(
              `ALCHEMIST quest progress=${questNow.progress} status=${questNow.status} ` +
                `expected=${baseQuestProgress + 1}/0 (goal=${questNow.goal})`
            );
          }
        }
        return { parent, claims, row, expectedGross, expectedXp, expectedRune, alchXp, questNow };
      }, 25_000, 500);

      await waitUntil(
        "brew rune life-xp via LifeRuneXpSpi",
        () => {
          // Same some() form as Slice 2A step 4 / Step 8 above.
          const values = lifeXpValues();
          if (!values.some((v) => v >= baseLifeXp + verified.expectedRune)) {
            throw new Error(
              `life-xp values=${values.join(",")} baseline=${baseLifeXp} expected some>=${baseLifeXp + verified.expectedRune}`
            );
          }
          return true;
        },
        27_000,
        500
      );

      // NOTE: the brew_rewarded PDC stamped on the taken bottle is asserted by unit
      // tests; here we only require the brewed potion itself reached the inventory.
      assertNoFuguLogErrors("brewing");
      const questPart =
        alchQuest && verified.questNow
          ? `quest slot=${alchQuest.slot} progress ${baseQuestProgress}->${verified.questNow.progress} (status=0)`
          : `no ACTIVE ALCHEMIST quest; quest-progress assertion skipped (job=4)`;
      return (
        `brew via manual clicks at ${BREW_POS.x},${BREW_POS.y},${BREW_POS.z} (bottle slot=${bottleSlot}): ` +
        `parent=${verified.parent.canonical_parent_id.slice(0, 12)} op=${verified.parent.operation_id} ` +
        `main_bps=${verified.parent.main_bps} lv=${verified.parent.lv_start} count=${verified.parent.count} claims=${verified.claims.join(",")}, ` +
        `LIFE_PAY ${verified.row.business_id} CONFIRMED gross=${verified.row.gross_minor} net=${verified.row.net_minor} treasury=0, ` +
        `ALCHEMIST xp ${baseAlchXp}->${verified.alchXp} (+${verified.expectedXp}), ` +
        `${questPart}, ` +
        `rune life-xp >= +${verified.expectedRune} in FuguCombat/players.yml, potion in inventory`
      );
    }, 240_000);
  } finally {
    try {
      if (bot1) bot1.quit("done");
    } catch {
      // ignore
    }
    try {
      if (typeof ctx.bots?.disconnect === "function") await ctx.bots.disconnect();
    } catch {
      // ignore
    }
  }
}
