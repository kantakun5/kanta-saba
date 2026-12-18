// B-166 Real-Time Wall-Mounted Market Boards live verification:
// - SQLite schema v3 (market_boards) & integrity_check
// - Player 100% SINK purchase (/kabu board buy 1x1 FUGU) & exact ledger debit
// - Admin grant (/kabu admin board give) for 2x2, 4x4, 6x2, 2x6
// - Real player block_place placement of ALL 5 sizes (1+4+16+12+12 = 45 GlowItemFrame tiles)
// - Real ClientboundMapItemDataPacket (128x128 map pixels) delivery & live price refresh
// - /kabu board set near line / 1h persisted to SQLite & /kabu board list
// - Normal right-click opens /kabu detail GUI
// - Non-owner (fugubot2) blocked from set/remove and backing wall block break
// - Clean player removal (/kabu board remove) returns item and removes entities + DB row

import { spawnSync } from "node:child_process";
import crypto from "node:crypto";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";

export const budgetMs = 8 * 60 * 1000;

export const configSwaps = [
  { target: "plugins/FuguMarket/config.yml", overlay: "overlays/market-verify.yml" },
];

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const COMMAND_GAP_MS = 11_000;

const AX = 10100;
const AY = 150;
const AZ = 10100;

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
  const py = path.join(os.tmpdir(), `fugu-b166-sql-${process.pid}.py`);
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

function parseEntityCount(raw) {
  const text = strip(raw);
  const m = text.match(/(\d+)/);
  return m ? Number(m[1]) : 0;
}

function countBoardItems(bot) {
  return bot.inventory.items().filter((i) => i.name === "glow_item_frame").reduce((s, i) => s + i.count, 0);
}

export async function run(ctx) {
  const serverHome = process.env.FUGU_SERVER;
  assertVerify(serverHome);
  const marketDb = path.join(serverHome, "plugins", "FuguMarket", "market.db");
  const lastCmd = new Map();
  let bot1 = null;
  let bot2 = null;
  let placeSeq = 1;
  const createdBoardIds = [];
  let mapPacketCount = 0;
  let full128Packets = 0;
  const receivedMapIds = new Set();
  const latestPixelHashByMapId = new Map();
  let onMapPacket = null;
  const restartPhase = (process.env.B166_RESTART_PHASE || "").trim().toLowerCase();

  function mQuery(sql, params = []) {
    return sqlJson(marketDb, sql, params);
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

  // B-238: /kabu board buy is two-step (Step 1 quote, Step 2
  // "/kabu board buy <size> [symbol] confirm <quoteId>"); settlement arrives
  // by Core mail and is claimed via /fugu claim before placement.
  function extractQuoteId(text) {
    const s = strip(text);
    const patterns = [
      /confirm\s+([A-Za-z0-9_-]{8,64})/,
      /見積ID[:：]\s*([A-Za-z0-9_-]{8,64})/,
      /quoteId\s*[:=]\s*([A-Za-z0-9_-]{8,64})/i,
      /\b([0-9a-fA-F]{8}-[0-9a-fA-F-]{27,})\b/,
    ];
    for (const pattern of patterns) {
      const match = s.match(pattern);
      if (match) return match[1];
    }
    return null;
  }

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

  async function kabuBoardBuy2Step(bot, size, symbol) {
    const step1Cmd = symbol ? `/kabu board buy ${size} ${symbol}` : `/kabu board buy ${size}`;
    const step1 = await command(
      bot,
      step1Cmd,
      (t) =>
        /決済が確定しました|を購入しました/.test(t) ||
        extractQuoteId(t) !== null ||
        /購入できませんでした|見積発行に失敗|OPTION_ARG_MISMATCH/.test(t),
      25_000
    );
    ctx.note(`kabu step1 ${size} ${symbol || ""}: ${step1}`);
    if (/決済が確定しました|を購入しました/.test(step1)) {
      await claimMailbox(bot);
      return step1;
    }
    if (/購入できませんでした|見積発行に失敗|OPTION_ARG_MISMATCH/.test(step1)) {
      throw new Error(`kabu quote rejected (${size} ${symbol || ""}): ${step1}`);
    }
    const quoteId = extractQuoteId(step1);
    if (!quoteId) throw new Error(`no quoteId in kabu step1 reply: ${step1}`);
    const step2Cmd = symbol
      ? `/kabu board buy ${size} ${symbol} confirm ${quoteId}`
      : `/kabu board buy ${size} confirm ${quoteId}`;
    const step2 = await command(
      bot,
      step2Cmd,
      (t) => /決済が確定しました|郵便|claim/.test(t) || /購入できませんでした|失敗|見つかりません/.test(t),
      25_000
    );
    ctx.note(`kabu step2 ${size} ${symbol || ""}: ${step2}`);
    if (/購入できませんでした|失敗|見つかりません/.test(step2) && !/決済が確定しました/.test(step2)) {
      throw new Error(`kabu confirm rejected (${size} ${symbol || ""}): ${step2}`);
    }
    await claimMailbox(bot);
    return step2;
  }

  function waitWindow(bot, timeoutMs = 15_000) {
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        bot.removeListener("windowOpen", onOpen);
        reject(new Error(`window did not open for ${bot.username}`));
      }, timeoutMs);
      function onOpen(window) {
        clearTimeout(timer);
        resolve(window);
      }
      bot.once("windowOpen", onOpen);
    });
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

  async function waitBlock(bot, x, y, z, expectName, timeoutMs = 15_000) {
    const Vec = bot.entity.position.constructor;
    const pos = new Vec(x, y, z);
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      const block = bot.blockAt(pos);
      if (block && block.name === expectName) return block;
      await ctx.sleep(150);
    }
    const actual = bot.blockAt(pos);
    throw new Error(`block (${x},${y},${z}) expected ${expectName}, got ${actual ? actual.name : "none"}`);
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
    const selDeadline = Date.now() + 4_000;
    while (Date.now() < selDeadline) {
      const held = await rcon(`data get entity ${bot.username} SelectedItem.id`);
      if (held.includes(`minecraft:${itemName}`)) return item;
      await ctx.sleep(150);
    }
    throw new Error(`server SelectedItem did not switch to ${itemName} for ${bot.username}`);
  }

  async function placeHeldBoardOnSouthWall(bot, wallX, wallY, wallZ) {
    await rcon(`tp ${bot.username} ${wallX + 0.5} ${wallY} ${wallZ + 3.2} 180 0`);
    const block = await waitBlock(bot, wallX, wallY, wallZ, "stone_bricks", 15_000);
    await equipHotbar(bot, "glow_item_frame");
    await bot.lookAt(block.position.offset(0.5, 0.5, 1.0), true);
    await ctx.sleep(250);
    const placedPromise = ctx.bots.waitMessage(bot, (l) => strip(l).includes("を設置しました"), 15_000);
    placeSeq += 1;
    bot._client.write("block_place", {
      hand: "main_hand",
      location: block.position,
      direction: 3,
      cursorX: 0.5,
      cursorY: 0.5,
      cursorZ: 1.0,
      insideBlock: false,
      worldBorderHit: false,
      sequence: placeSeq,
    });
    const reply = strip(await placedPromise);
    const idMatch = reply.match(/ID:([0-9a-f]{8})/i);
    if (idMatch) createdBoardIds.push(idMatch[1]);
    return reply;
  }

  try {
    await ctx.step("2ボット参加・スキーマv3確認・取引ウォール構築", async () => {
      bot1 = await ctx.bots.join(BOT1);
      bot2 = await ctx.bots.join(BOT2);
      onMapPacket = (pkt) => {
        const mapId = pkt && (typeof pkt.itemDamage === "number" ? pkt.itemDamage : pkt.mapId);
        if (typeof mapId === "number") {
          receivedMapIds.add(mapId);
          mapPacketCount += 1;
          if (pkt.columns === 128 && pkt.rows === 128 && pkt.data && pkt.data.length === 16384) {
            full128Packets += 1;
            const digest = crypto.createHash("sha256").update(pkt.data).digest("hex").slice(0, 16);
            latestPixelHashByMapId.set(mapId, digest);
          }
        }
      };
      bot1._client.on("map", onMapPacket);

      await rcon(`gamemode survival ${BOT1}`);
      await rcon(`gamemode survival ${BOT2}`);
      await rcon(`effect give ${BOT1} minecraft:resistance 600 4 true`);
      await rcon(`effect give ${BOT2} minecraft:resistance 600 4 true`);
      await rcon(`clear ${BOT1}`);
      await rcon(`clear ${BOT2}`);
      await rcon(`time set day`);

      if (restartPhase !== "verify") {
        // Clean any pre-existing boards in test arena
        const existing = mQuery("SELECT id FROM market_boards WHERE origin_x >= ? AND origin_x <= ?", [AX, AX + 30]);
        for (const row of existing) {
          await rcon(`kabu admin board remove ${row.id}`);
        }
      }

      // Verify schema v3+
      const uv = Number(mQuery("PRAGMA user_version")[0].user_version);
      if (uv < 3) throw new Error(`expected user_version>=3, got ${uv}`);
      const integ = mQuery("PRAGMA integrity_check")[0];
      if (String(integ.integrity_check).toLowerCase() !== "ok") {
        throw new Error(`integrity_check failed: ${JSON.stringify(integ)}`);
      }
      const tables = new Set(mQuery("SELECT name FROM sqlite_master WHERE type='table'").map((r) => r.name));
      if (!tables.has("market_boards")) throw new Error("missing market_boards table");

      // Forceload sky arena chunks before building wall + front/rear deck
      await rcon(`forceload add ${AX - 4} ${AZ - 4} ${AX + 30} ${AZ + 14}`);
      if (restartPhase !== "verify") {
        await rcon(`fill ${AX} ${AY - 1} ${AZ - 4} ${AX + 26} ${AY + 8} ${AZ + 10} minecraft:air`);
        await rcon(`fill ${AX} ${AY - 1} ${AZ - 4} ${AX + 26} ${AY - 1} ${AZ + 10} minecraft:smooth_stone`);
        await rcon(`fill ${AX} ${AY} ${AZ} ${AX + 26} ${AY + 7} ${AZ} minecraft:stone_bricks`);
        await rcon(`fill ${AX + 2} ${AY - 1} ${AZ + 4} ${AX + 24} ${AY - 1} ${AZ + 4} minecraft:sea_lantern`);
      }
      await rcon(`tp ${BOT1} ${AX + 10.5} ${AY} ${AZ + 5.5} 180 0`);
      await rcon(`tp ${BOT2} ${AX + 1.5} ${AY} ${AZ + 4.5} 180 0`);
      await ctx.sleep(1_000);

      // Populate market ticks, FX, and NEWS for board rendering
      await rcon("kabu admin tick");
      await rcon("kabu admin fx USDJPY 154.82");
      await rcon("kabu admin news B166稼働確認 | 全5サイズ株価ボードのライブ検証");

      let b1 = await balance(bot1);
      if (b1 < 5_000) {
        await rcon(`fugu grant ${BOT1} 5000`);
        b1 = await balance(bot1);
      }
      return `user_version=3, integrity=ok, ${BOT1}=${b1.toFixed(2)}`;
    }, 120_000);

    if (restartPhase === "seed") {
      await ctx.step("再起動永続化シード: 2x2 FUGU ボード設置", async () => {
        const giveOut = await rcon(`kabu admin board give ${BOT1} 2x2 FUGU`);
        if (!giveOut.includes("付与しました")) throw new Error(`admin give failed: ${giveOut}`);
        await waitUntil("2x2 seed item", () => countBoardItems(bot1) >= 1, 8_000);
        const placedMsg = await placeHeldBoardOnSouthWall(bot1, AX + 3, AY, AZ);
        ctx.note(placedMsg);
        await waitUntil("2x2 seed consumed", () => countBoardItems(bot1) === 0, 8_000);
        const cnt = parseEntityCount(
          await rcon(`execute if entity @e[type=minecraft:glow_item_frame,x=${AX},y=${AY - 1},z=${AZ},dx=26,dy=9,dz=3]`)
        );
        if (cnt !== 4) throw new Error(`expected 4 seed frames, got ${cnt}`);
        const rows = mQuery("SELECT id, map_ids FROM market_boards WHERE origin_x = ? AND origin_z = ?", [AX + 3, AZ]);
        if (rows.length !== 1) throw new Error(`expected 1 seed DB row, got ${rows.length}`);
        await waitUntil("4 seed map packets", () => receivedMapIds.size >= 4 && full128Packets >= 4, 12_000);
        return `seeded 2x2 board id=${rows[0].id.slice(0, 8)} frames=4 maps=${rows[0].map_ids}`;
      }, 60_000);
      return;
    }

    if (restartPhase === "verify") {
      await ctx.step("サーバー再起動後の復元・非重複・配信・右クリックGUI検証", async () => {
        const rows = mQuery("SELECT id, size, map_ids FROM market_boards WHERE origin_x = ? AND origin_z = ?", [AX + 3, AZ]);
        if (rows.length !== 1 || rows[0].size !== "2x2") {
          throw new Error(`expected persisted 2x2 row after restart, got ${JSON.stringify(rows)}`);
        }
        const expectedMapIds = String(rows[0].map_ids || "").split(",").filter(Boolean).map(Number);
        if (expectedMapIds.length !== 4) {
          throw new Error(`expected 4 persisted map_ids, got ${expectedMapIds.length}`);
        }
        await rcon(`tp ${BOT1} ${AX + 3.5} ${AY} ${AZ + 3.0} 180 0`);
        await ctx.sleep(1_200);
        const cnt = parseEntityCount(
          await rcon(`execute if entity @e[type=minecraft:glow_item_frame,x=${AX},y=${AY - 1},z=${AZ},dx=26,dy=9,dz=3]`)
        );
        if (cnt !== 4) {
          throw new Error(`expected exact 4 restored frames after restart (no duplicates), got ${cnt}`);
        }
        await waitUntil(
          "all 4 persisted map IDs rendered after restart",
          () => expectedMapIds.every((id) => latestPixelHashByMapId.has(id)),
          15_000
        );
        const nearFrame = Object.values(bot1.entities).find(
          (e) => e && e.name === "glow_item_frame" && e.position.distanceTo(bot1.entity.position) < 4.5
        );
        if (!nearFrame) throw new Error("no restored glow_item_frame visible to client");
        await bot1.lookAt(nearFrame.position.offset(0, 0.25, 0), true).catch(() => {});
        await ctx.sleep(200);
        const winPromise = waitWindow(bot1, 15_000);
        bot1._client.write("use_entity", {
          target: nearFrame.id,
          hand: "main_hand",
          location: { x: 0, y: 0.25, z: 0 },
          sneaking: false,
        });
        const win = await winPromise;
        bot1.closeWindow(win);

        const remOut = await rcon(`kabu admin board remove ${rows[0].id}`);
        if (!remOut.includes("を撤去しました")) throw new Error(`post-restart remove failed: ${remOut}`);
        const leftFrames = parseEntityCount(
          await rcon(`execute if entity @e[type=minecraft:glow_item_frame,x=${AX},y=${AY - 1},z=${AZ},dx=26,dy=9,dz=3]`)
        );
        if (leftFrames !== 0) throw new Error(`expected 0 frames after cleanup, got ${leftFrames}`);
        return `restored 2x2 after Paper restart: 4/4 frames (no dup), 4/4 persisted maps rendered, GUI OK, cleaned`;
      }, 90_000);
      return;
    }

    await ctx.step("一般プレイヤー 100% SINK 購入 (/kabu board buy 1x1 FUGU)", async () => {
      // B-238 fixture: market boards are blocks-trader (Tobii) equipment.
      ctx.note("unlock blocks -> " + (await rcon(`fuguvillager unlock ${BOT1} blocks b238-live-test-fixture`)));
      const before = await balance(bot1);
      const buyMsg = await kabuBoardBuy2Step(bot1, "1x1", "FUGU");
      ctx.note(buyMsg);
      await waitUntil("1x1 board item in inventory", () => countBoardItems(bot1) >= 1, 10_000);
      const after = await balance(bot1);
      const spent = Math.round((before - after) * 100);
      if (spent !== 100_000) {
        throw new Error(`expected exact 1000.00 coin SINK debit, got ${(spent / 100).toFixed(2)} (${before} -> ${after})`);
      }
      return `bought 1x1 FUGU (-1000.00 SINK, items=${countBoardItems(bot1)})`;
    }, 90_000);

    await ctx.step("全5サイズ (1x1 / 2x2 / 4x4 / 6x2 / 2x6) 実設置＆マップ配信検証", async () => {
      // 1) Place the bought 1x1 board at (AX+1, AY, AZ)
      const r1 = await placeHeldBoardOnSouthWall(bot1, AX + 1, AY, AZ);
      ctx.note(r1);
      await waitUntil("1x1 item consumed", () => countBoardItems(bot1) === 0, 8_000);

      // 2-5) Give & place remaining 4 sizes via /kabu admin board give
      const placements = [
        { size: "2x2", inst: "FUGU", x: AX + 3, tiles: 4 },
        { size: "4x4", inst: "FUGU", x: AX + 6, tiles: 16 },
        { size: "6x2", inst: "FUGU", x: AX + 11, tiles: 12 },
        { size: "2x6", inst: "USDJPY", x: AX + 18, tiles: 12 },
      ];
      for (const p of placements) {
        const giveOut = await rcon(`kabu admin board give ${BOT1} ${p.size} ${p.inst}`);
        if (!giveOut.includes("付与しました")) throw new Error(`admin give failed: ${giveOut}`);
        await waitUntil(`${p.size} item received`, () => countBoardItems(bot1) >= 1, 8_000);
        const placedMsg = await placeHeldBoardOnSouthWall(bot1, p.x, AY, AZ);
        ctx.note(placedMsg);
        await waitUntil(`${p.size} item consumed`, () => countBoardItems(bot1) === 0, 8_000);
      }

      // Verify exact entity count: 1 + 4 + 16 + 12 + 12 = 45 GlowItemFrame tiles
      const countRaw = await rcon(
        `execute if entity @e[type=minecraft:glow_item_frame,x=${AX},y=${AY - 1},z=${AZ},dx=26,dy=9,dz=3]`
      );
      const entityCount = parseEntityCount(countRaw);
      if (entityCount !== 45) {
        throw new Error(`expected 45 GlowItemFrame tiles for 5 sizes, got ${entityCount} (${countRaw})`);
      }

      // Verify DB persistence for all 5 boards
      const dbRows = mQuery(
        "SELECT id, size, instrument, map_ids FROM market_boards WHERE origin_x >= ? AND origin_x <= ? ORDER BY origin_x ASC",
        [AX, AX + 26]
      );
      if (dbRows.length !== 5) {
        throw new Error(`expected 5 DB rows in market_boards, got ${dbRows.length}`);
      }
      const totalMapIds = dbRows.reduce((acc, r) => acc + String(r.map_ids || "").split(",").filter(Boolean).length, 0);
      if (totalMapIds !== 45) {
        throw new Error(`expected 45 persisted map_ids, got ${totalMapIds}`);
      }

      // Verify live MapItemData packets delivered to viewer
      await waitUntil("map packets >= 30", () => receivedMapIds.size >= 30 && full128Packets >= 30, 15_000);

      // Frame wall overview shot
      await rcon(`tp ${BOT1} ${AX + 10.5} ${AY + 1} ${AZ + 9.2} 180 6`);
      await ctx.sleep(1_200);
      if (typeof ctx.shot === "function") {
        await ctx.shot(bot1, "b166-boards-wall");
      }
      return `5 sizes mounted (45 frames, 45 mapIds, client received ${receivedMapIds.size} unique maps / ${full128Packets} full128 / ${mapPacketCount} pkts)`;
    }, 120_000);

    await ctx.step("設定変更 (line/1h)・一覧・リアルタイム価格更新配信・右クリックGUI確認", async () => {
      // Stand near 2x2 board at (AX+3..4)
      await rcon(`tp ${BOT1} ${AX + 3.5} ${AY} ${AZ + 3.0} 180 0`);
      await ctx.sleep(600);
      const setLine = await command(bot1, "/kabu board set near line", (t) => t.includes("ライン"));
      ctx.note(setLine);
      const set1h = await command(bot1, "/kabu board set near 1h", (t) => t.includes("時間軸 1h"));
      ctx.note(set1h);
      const listMsg = await command(bot1, "/kabu board list", (t) => t.includes("設置中の株価ボード（5枚）"));
      ctx.note(listMsg);

      const row2x2 = mQuery("SELECT timeframe, chart_style FROM market_boards WHERE origin_x = ? AND origin_z = ?", [AX + 3, AZ]);
      if (row2x2.length !== 1 || row2x2[0].timeframe !== "1h" || row2x2[0].chart_style !== "line") {
        throw new Error(`2x2 DB settings mismatch: ${JSON.stringify(row2x2)}`);
      }

      // Verify real 128x128 pixel-buffer digest changes on the 1x1 FUGU board after price update (no false positives)
      const row1x1 = mQuery("SELECT map_ids FROM market_boards WHERE origin_x = ? AND origin_z = ?", [AX + 1, AZ]);
      if (row1x1.length !== 1) throw new Error(`1x1 board DB row missing: ${JSON.stringify(row1x1)}`);
      const mapId1x1 = Number(String(row1x1[0].map_ids || "").split(",")[0]);
      await waitUntil(`baseline pixel digest for mapId=${mapId1x1}`, () => latestPixelHashByMapId.has(mapId1x1), 10_000);
      const beforeHash = latestPixelHashByMapId.get(mapId1x1);
      const beforePkts = mapPacketCount;
      await rcon("kabu admin price FUGU 125");
      await waitUntil(
        `pixel digest change for mapId=${mapId1x1}`,
        () => latestPixelHashByMapId.get(mapId1x1) && latestPixelHashByMapId.get(mapId1x1) !== beforeHash,
        15_000
      );
      const afterHash = latestPixelHashByMapId.get(mapId1x1);
      const deltaPkts = mapPacketCount - beforePkts;

      // Normal right-click on nearby GlowItemFrame opens /kabu detail GUI
      const nearFrame = Object.values(bot1.entities).find(
        (e) => e && e.name === "glow_item_frame" && e.position.distanceTo(bot1.entity.position) < 4.5
      );
      if (!nearFrame) throw new Error("no nearby glow_item_frame found for right-click test");
      await bot1.lookAt(nearFrame.position.offset(0, 0.25, 0), true).catch(() => {});
      await ctx.sleep(200);
      const winPromise = waitWindow(bot1, 15_000);
      bot1._client.write("use_entity", {
        target: nearFrame.id,
        hand: "main_hand",
        location: { x: 0, y: 0.25, z: 0 },
        sneaking: false,
      });
      const win = await winPromise;
      bot1.closeWindow(win);

      return `set(line/1h) persisted, mapId=${mapId1x1} pixels ${beforeHash}->${afterHash} (+${deltaPkts} pkts), right-click GUI opened`;
    }, 120_000);

    await ctx.step("非所有者保護 (set/remove拒否・背面壁破壊保護)", async () => {
      const firstId = createdBoardIds[0];
      if (!firstId) throw new Error("missing first board id");
      const denySet = await command(bot2, `/kabu board set ${firstId} NEON`, (t) => t.includes("所有者または管理者のみ"));
      ctx.note(`bot2 set -> ${denySet}`);
      const denyRem = await command(bot2, `/kabu board remove ${firstId}`, (t) => t.includes("所有者または管理者のみ"));
      ctx.note(`bot2 remove -> ${denyRem}`);

      // Move bot2 behind the wall at (AX+1, AY, AZ-1.5) and try breaking backing block (AX+1, AY, AZ)
      await rcon(`give ${BOT2} minecraft:netherite_pickaxe 1`);
      await rcon(`effect give ${BOT2} minecraft:haste 60 4 true`);
      await rcon(`tp ${BOT2} ${AX + 1.5} ${AY} ${AZ - 1.5} 0 0`);
      await ctx.sleep(600);
      await equipHotbar(bot2, "netherite_pickaxe");
      const wallBlock = await waitBlock(bot2, AX + 1, AY, AZ, "stone_bricks", 10_000);
      await bot2.lookAt(wallBlock.position.offset(0.5, 0.5, 0.0), true).catch(() => {});
      const wallDenyWait = ctx.bots.waitMessage(bot2, (l) => strip(l).includes("破壊できません"), 12_000);
      await bot2.dig(wallBlock, true).catch(() => {});
      const wallDeny = strip(await wallDenyWait);
      ctx.note(`bot2 wall break -> ${wallDeny}`);
      const checkStillSolid = await rcon(`execute if block ${AX + 1} ${AY} ${AZ} minecraft:stone_bricks`);
      if (!checkStillSolid.includes("passed") && !checkStillSolid.includes("成功")) {
        throw new Error(`backing wall block was not preserved: ${checkStillSolid}`);
      }

      // Piston push protection against backing wall (AX+3, AY, AZ)
      await rcon(`setblock ${AX + 3} ${AY} ${AZ - 1} minecraft:piston[facing=south]`);
      await rcon(`setblock ${AX + 3} ${AY} ${AZ - 2} minecraft:redstone_block`);
      await ctx.sleep(700);
      const pistonWall = await rcon(`execute if block ${AX + 3} ${AY} ${AZ} minecraft:stone_bricks`);
      if (!pistonWall.includes("passed") && !pistonWall.includes("成功")) {
        throw new Error(`piston moved protected backing wall: ${pistonWall}`);
      }
      await rcon(`setblock ${AX + 3} ${AY} ${AZ - 2} minecraft:air`);
      await rcon(`setblock ${AX + 3} ${AY} ${AZ - 1} minecraft:air`);

      // TNT explosion protection against backing wall & frames
      await rcon(`tp ${BOT2} ${AX + 1.5} ${AY} ${AZ - 3.5} 0 0`);
      await rcon(`summon minecraft:tnt ${AX + 1.5} ${AY} ${AZ - 1.5} {fuse:5}`);
      await ctx.sleep(1_400);
      const tntWall = await rcon(`execute if block ${AX + 1} ${AY} ${AZ} minecraft:stone_bricks`);
      if (!tntWall.includes("passed") && !tntWall.includes("成功")) {
        throw new Error(`TNT broke protected backing wall: ${tntWall}`);
      }
      const postBlastFrames = parseEntityCount(
        await rcon(`execute if entity @e[type=minecraft:glow_item_frame,x=${AX},y=${AY - 1},z=${AZ},dx=26,dy=9,dz=3]`)
      );
      if (postBlastFrames !== 45) {
        throw new Error(`expected 45 frames intact after piston+TNT, got ${postBlastFrames}`);
      }
      return "non-owner set/remove denied + backing wall/piston/TNT protected (45/45 frames intact)";
    }, 90_000);

    await ctx.step("チャンクアンロード再読込（重複ゼロ）＆未読込遠隔撤去（残存額縁ゼロ）検証", async () => {
      const farX = AX + 1200;
      const farZ = AZ + 1200;
      await rcon(`forceload add ${farX - 2} ${farZ - 2} ${farX + 2} ${farZ + 2}`);
      await rcon(`fill ${farX - 1} ${AY - 1} ${farZ - 1} ${farX + 1} ${AY - 1} ${farZ + 1} minecraft:stone`);
      await rcon(`forceload remove ${AX - 4} ${AZ - 4} ${AX + 30} ${AZ + 14}`);
      await rcon(`tp ${BOT1} ${farX + 0.5} ${AY} ${farZ + 0.5} 0 0`);
      await rcon(`tp ${BOT2} ${farX + 0.5} ${AY} ${farZ + 0.5} 0 0`);
      const assertUnloaded = async (label) => {
        await waitUntil(label, async () => {
          const r = await rcon(`execute unless loaded ${AX + 1} ${AY} ${AZ}`);
          return r.includes("passed") || r.includes("成功");
        }, 35_000);
      };
      await assertUnloaded("arena chunk truly unloaded before reload check");

      // Return to arena -> EntitiesLoadEvent must NOT duplicate frames
      await rcon(`tp ${BOT1} ${AX + 10.5} ${AY} ${AZ + 5.5} 180 0`);
      await ctx.sleep(2_000);
      const afterReloadCount = parseEntityCount(
        await rcon(`execute if entity @e[type=minecraft:glow_item_frame,x=${AX},y=${AY - 1},z=${AZ},dx=26,dy=9,dz=3]`)
      );
      if (afterReloadCount !== 45) {
        throw new Error(`chunk reload duplicated/lost frames: expected 45, got ${afterReloadCount}`);
      }

      // Move away again and prove chunk actually unloaded BEFORE remote /kabu board remove
      await rcon(`tp ${BOT1} ${farX + 0.5} ${AY} ${farZ + 0.5} 0 0`);
      await assertUnloaded("arena chunk truly unloaded before remote remove");
      const firstId = createdBoardIds[0];
      const remMsg = await command(bot1, `/kabu board remove ${firstId}`, (t) => t.includes("を撤去しました"));
      ctx.note(remMsg);
      await waitUntil("returned 1x1 board item", () => countBoardItems(bot1) === 1, 8_000);

      // Return to arena -> removed 1x1 frame must be 0 and total frames must be exactly 44 (no orphan dupe)
      await rcon(`forceload add ${AX - 4} ${AZ - 4} ${AX + 30} ${AZ + 14}`);
      await rcon(`tp ${BOT1} ${AX + 10.5} ${AY} ${AZ + 5.5} 180 0`);
      await ctx.sleep(1_800);
      const afterRemoteRemove = parseEntityCount(
        await rcon(`execute if entity @e[type=minecraft:glow_item_frame,x=${AX},y=${AY - 1},z=${AZ},dx=26,dy=9,dz=3]`)
      );
      if (afterRemoteRemove !== 44) {
        throw new Error(`expected 44 frames after remote unloaded remove, got ${afterRemoteRemove}`);
      }
      const removedTileFrames = parseEntityCount(
        await rcon(`execute if entity @e[type=minecraft:glow_item_frame,x=${AX + 1},y=${AY},z=${AZ + 1},dx=0,dy=0,dz=0]`)
      );
      if (removedTileFrames !== 0) {
        throw new Error(`orphan frame remained at removed 1x1 tile: ${removedTileFrames}`);
      }

      // Remove remaining 4 via admin board remove
      for (let i = 1; i < createdBoardIds.length; i++) {
        const out = await rcon(`kabu admin board remove ${createdBoardIds[i]}`);
        if (!out.includes("を撤去しました")) throw new Error(`admin remove failed: ${out}`);
      }

      const countRaw = await rcon(
        `execute if entity @e[type=minecraft:glow_item_frame,x=${AX},y=${AY - 1},z=${AZ},dx=26,dy=9,dz=3]`
      );
      const remainingEntities = parseEntityCount(countRaw);
      if (remainingEntities !== 0) {
        throw new Error(`expected 0 GlowItemFrame entities after cleanup, got ${remainingEntities}`);
      }
      const dbLeft = mQuery(
        "SELECT id FROM market_boards WHERE origin_x >= ? AND origin_x <= ?",
        [AX, AX + 26]
      );
      if (dbLeft.length !== 0) {
        throw new Error(`expected 0 DB rows after cleanup, got ${dbLeft.length}`);
      }
      return "chunk reload 45/45 (0 dup) + remote unloaded remove 44/44 (0 orphan) + full cleanup 0/0";
    }, 150_000);
  } finally {
    try {
      if (bot1 && onMapPacket) bot1._client.removeListener("map", onMapPacket);
    } catch {}
    try {
      if (restartPhase !== "seed") {
        const leftovers = mQuery("SELECT id FROM market_boards WHERE origin_x >= ? AND origin_x <= ?", [AX, AX + 26]);
        for (const row of leftovers) {
          await rcon(`kabu admin board remove ${row.id}`).catch(() => {});
        }
        await rcon(`fill ${AX} ${AY - 1} ${AZ - 4} ${AX + 26} ${AY + 8} ${AZ + 10} minecraft:air`).catch(() => {});
      }
      await rcon(`fill ${AX + 1199} ${AY - 1} ${AZ + 1199} ${AX + 1201} ${AY - 1} ${AZ + 1201} minecraft:air`).catch(() => {});
      await rcon(`forceload remove ${AX + 1198} ${AZ + 1198} ${AX + 1202} ${AZ + 1202}`).catch(() => {});
      await rcon(`forceload remove ${AX - 4} ${AZ - 4} ${AX + 30} ${AZ + 14}`).catch(() => {});
      await rcon(`clear ${BOT1}`).catch(() => {});
      await rcon(`clear ${BOT2}`).catch(() => {});
      await rcon("kabu admin price FUGU 100").catch(() => {});
    } catch {}
  }
}
