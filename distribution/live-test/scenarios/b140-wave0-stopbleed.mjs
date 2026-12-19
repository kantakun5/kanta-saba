// B-140 (Wave 0 経済緊急止血) 実機ライブ検証シナリオ
// 1. 起動＆対象12プラグイン確認
// 2. スロット最低賭け金 100 コイン (ECO-C03 / P1-1)
// 3. 無料訓練かかしの /shop sell 売却拒否 (P1-2)
// 4. /raid test 非 OP 拒否 (ECO-C08)
// 5. /fugu claim 満杯時非隔離＆空き作成後の正常受取 (ECO-C10 / P0-1)
// 6. SignShop 保護＆取引 (ECO-C14 / C15)

import fs from "node:fs";

export const budgetMs = 8 * 60 * 1000;

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const COMMAND_GAP_MS = 11_000;

const EXPECTED_PLUGINS = [
  "FuguGacha",
  "FuguVillagerBridge",
  "FuguMinionBridge",
  "FuguEnchantBridge",
  "FuguRpg",
  "FuguCrafting",
  "FuguRaid",
  "FuguPlayerUx",
  "FuguBags",
  "FuguAuction",
  "FuguSignShop",
  "FuguCore",
];

const SHOP_SPOTS = [
  [34000, 200, 34000],
  [34000, 160, 34000],
  [35000, 200, 35000],
];

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

function parseBalance(text) {
  const match = strip(text).match(/残高=([0-9]+(?:\.[0-9]+)?)/);
  if (!match) throw new Error(`no balance in: ${strip(text)}`);
  return Number(match[1]);
}

function cents(value) {
  return Math.round(value * 100);
}

function passed(text) {
  return /passed|成功/i.test(strip(text));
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

function readNewLog() {
  const file = process.env.FUGU_LOG;
  if (!file) return "";
  const offset = Number(process.env.FUGU_LOG_OFFSET || 0);
  const stat = fs.statSync(file);
  const start = Number.isFinite(offset) && offset > 0 && offset < stat.size ? offset : 0;
  const fd = fs.openSync(file, "r");
  try {
    const buf = Buffer.alloc(stat.size - start);
    fs.readSync(fd, buf, 0, buf.length, start);
    return buf.toString("utf8");
  } finally {
    fs.closeSync(fd);
  }
}

export async function run(ctx) {
  const lastCmd = new Map();
  const chats = new Map();
  let bot1 = null;
  let bot2 = null;
  let luckEnabled = false;
  let forceload = null;
  let platform = null;
  let chest = null;
  let sign = null;
  let shopReady = false;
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

  async function balanceOf(bot) {
    const line = await command(bot, "/fugu balance", (t) => t.includes("の残高="));
    return parseBalance(line);
  }

  async function ensureBalance(bot, minCoins) {
    const current = await balanceOf(bot);
    if (current >= minCoins) return current;
    const needed = Math.ceil(minCoins - current + 50);
    await rcon(`op ${bot.username}`);
    try {
      const ok = await command(
        bot,
        `/fugu asyncreward ${needed}`,
        (t) => t.includes("asyncreward OK") || t.includes("asyncreward 失敗"),
        20_000
      );
      if (!ok.includes("asyncreward OK")) {
        throw new Error(`asyncreward failed for ${bot.username}: ${ok}`);
      }
    } finally {
      await rcon(`deop ${bot.username}`);
    }
    return await balanceOf(bot);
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

  async function findSign(origin) {
    const faces = [
      [1, 0],
      [-1, 0],
      [0, 1],
      [0, -1],
    ];
    for (const [dx, dz] of faces) {
      const block = { x: origin.x + dx, y: origin.y, z: origin.z + dz };
      const reply = await rcon(
        `execute in minecraft:overworld if block ${block.x} ${block.y} ${block.z} minecraft:oak_wall_sign`
      );
      if (passed(reply)) return block;
    }
    return null;
  }

  async function leftClick(bot, block, mode) {
    await bot.lookAt(block.position.offset(0.5, 0.5, 0.5), true);
    await ctx.sleep(250);
    if (mode === "dig") {
      let digError = "";
      const digging = bot.dig(block, true).catch((err) => {
        digError = err && err.message ? err.message : String(err);
      });
      await ctx.sleep(250);
      try {
        bot.stopDigging();
      } catch (err) {
        digError = digError || err.message;
      }
      await Promise.race([digging, ctx.sleep(800)]);
      if (digError) ctx.note(`dig ${bot.username}: ${digError}`);
      return;
    }
    const sequence = ((bot._b140DigSeq || 0) + 1) & 65535;
    bot._b140DigSeq = sequence;
    try {
      bot.swingArm();
    } catch (err) {
      ctx.note(`swing ${bot.username}: ${err.message}`);
    }
    bot._client.write("block_dig", {
      status: 0,
      location: block.position,
      face: 1,
      sequence,
    });
    bot._client.write("block_dig", {
      status: 1,
      location: block.position,
      face: 1,
      sequence,
    });
  }

  async function closeIfOpen(bot) {
    if (bot && bot.currentWindow) {
      try {
        await bot.closeWindow(bot.currentWindow);
      } catch {
        // already closed
      }
      await ctx.sleep(300);
    }
  }

  try {
    // 1. 起動＆プラグイン確認
    await ctx.step(
      "起動＆12プラグイン確認",
      async () => {
        let version = await rcon("version");
        for (let i = 0; i < 10 && /Checking version/i.test(version) && !/Paper/i.test(version); i++) {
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

        const logText = readNewLog();
        if (/migration failed|FuguCore failed to start/i.test(logText)) {
          throw new Error("FuguCore failed during startup");
        }
        const scan = ctx.log.scanErrors();
        if (scan.fuguOrViaCount > 0) {
          const sample = scan.lines.filter((l) => l.fuguOrVia).slice(0, 3).map((l) => l.text).join(" || ");
          throw new Error(`startup fugu/via errors: ${sample}`);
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
        }
        await ctx.sleep(1_000);
        return `12 plugins OK; fuguViaErr=${scan.fuguOrViaCount}; joined ${BOT1}, ${BOT2}`;
      },
      180_000
    );

    // 2. スロット最低賭け金 100 コイン (ECO-C03 / P1-1)
    await ctx.step(
      "スロット最低賭け金100拒否と100勝利",
      async () => {
        const funded = await ensureBalance(bot1, 200);
        ctx.note(`bot1 initial balance=${funded}`);

        for (const badStake of ["1", "10"]) {
          const refused = await command(
            bot1,
            `/slot ${badStake}`,
            (t) => t.includes("最低賭け金") || t.includes("不正") || t.includes("上限")
          );
          ctx.note(`/slot ${badStake} -> ${refused}`);
          if (!refused.includes("最低賭け金")) {
            throw new Error(`/slot ${badStake} expected 最低賭け金, got: ${refused}`);
          }
        }
        await ctx.shot(bot1, "slot-min-refused");

        await rcon(`op ${BOT1}`);
        try {
          luckEnabled = true;
          const luckReply = await command(
            bot1,
            "/slot luck apple",
            (t) => t.includes("リンゴ") || t.includes("必要") || t.includes("テスト")
          );
          if (!luckReply.includes("リンゴ")) {
            throw new Error(`/slot luck apple failed: ${luckReply}`);
          }

          const before = await balanceOf(bot1);
          await pause(bot1);
          const spinMsgPromise = ctx.bots.waitMessage(
            bot1,
            (line) => {
              const t = strip(line);
              return t.includes("当たり") || t.includes("はずれ") || t.includes("仕事で稼ぐ") || t.includes("失敗");
            },
            40_000
          );
          bot1.chat("/slot 100");
          const spinMsg = strip(await spinMsgPromise);
          ctx.note(`/slot 100 -> ${spinMsg}`);
          if (!spinMsg.includes("当たり") || !spinMsg.includes("賭け金込み")) {
            throw new Error(`expected 2x win on /slot 100, got: ${spinMsg}`);
          }
          await closeIfOpen(bot1);

          const after = await balanceOf(bot1);
          if (cents(after - before) !== 10_000) {
            throw new Error(`slot 100 win delta=${after - before} (want +100.00), before=${before} after=${after}`);
          }
          await ctx.shot(bot1, "slot-100-win");

          await command(bot1, "/slot luck off", (t) => t.includes("本番") || t.includes("解除") || t.includes("テスト"));
          luckEnabled = false;
          return `refused 1 & 10; /slot 100 win ${before} -> ${after}`;
        } finally {
          await rcon(`deop ${BOT1}`);
        }
      },
      150_000
    );

    // 3. 管理配布訓練かかしの /shop sell 売却拒否 (P1-2 / B-238 admin grant)
    await ctx.step(
      "訓練かかしの/shop sell売却拒否",
      async () => {
        await rcon(`clear ${BOT1}`);
        await until("bot1 cleared", () => countItem(bot1, "armor_stand") === 0, 10_000);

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
            await until("training dummy in inventory", () => countItem(bot1, "armor_stand") >= 1, 2_000);
            dummyGranted = true;
          } catch {
            // Scan still in flight (fail-closed, no item): retry the grant.
          }
        }
        if (!dummyGranted) {
          throw new Error("training dummy in inventory timed out after 45s of combat admin dummy retries");
        }
        const beforeBal = await balanceOf(bot1);

        const unlockReply = await rcon(`fuguvillager unlock ${BOT1} blackmarket`);
        ctx.note(`unlock blackmarket -> ${unlockReply}`);

        await pause(bot1);
        const opened = new Promise((resolve, reject) => {
          const onOpen = (win) => {
            if (!windowTitle(win).includes("Fugu村人")) return;
            clearTimeout(timer);
            bot1.removeListener("windowOpen", onOpen);
            resolve(win);
          };
          const timer = setTimeout(() => {
            bot1.removeListener("windowOpen", onOpen);
            reject(new Error("shop sell window timeout"));
          }, 15_000);
          bot1.on("windowOpen", onOpen);
        });
        opened.catch(() => {});
        bot1.chat("/shop sell");
        const win = await opened;
        await ctx.sleep(600);

        const bottomStart = Number.isFinite(win.inventoryStart)
          ? win.inventoryStart
          : Math.max(0, (win.slots || []).length - 36);
        let dummySlot = -1;
        for (let i = bottomStart; i < (win.slots || []).length; i += 1) {
          if (win.slots[i] && win.slots[i].name === "armor_stand") {
            dummySlot = i;
            break;
          }
        }
        if (dummySlot < 0) {
          throw new Error("training dummy armor_stand not found in /shop sell bottom inventory");
        }

        const refusedPromise = ctx.bots.waitMessage(
          bot1,
          (t) => {
            const s = strip(t);
            return s.includes("買い取れません") || s.includes("売れません") || s.includes("売却:");
          },
          15_000
        );
        await bot1.clickWindow(dummySlot, 0, 0);
        const refused = strip(await refusedPromise);
        ctx.note(`shop sell dummy -> ${refused}`);
        if (!refused.includes("買い取れません")) {
          throw new Error(`expected 買い取れません, got: ${refused}`);
        }

        await closeIfOpen(bot1);
        await ctx.sleep(400);
        const afterCount = countItem(bot1, "armor_stand");
        if (afterCount !== 1) {
          throw new Error(`training dummy vanished after blocked sell: count=${afterCount}`);
        }
        const afterBal = await balanceOf(bot1);
        if (cents(afterBal - beforeBal) !== 0) {
          throw new Error(`balance changed on blocked dummy sell: ${beforeBal} -> ${afterBal}`);
        }
        await ctx.shot(bot1, "dummy-sell-blocked");
        return `blocked (${refused}); dummy kept; bal=${afterBal}`;
      },
      120_000
    );

    // 4. /raid test 非 OP 拒否 (ECO-C08)
    await ctx.step(
      "/raid test 非OP拒否",
      async () => {
        await rcon(`deop ${BOT2}`);
        await ctx.sleep(400);
        const beforeDim = await rcon(`data get entity ${BOT2} Dimension`);
        if (beforeDim.includes("fugu_raid")) {
          throw new Error(`${BOT2} already in fugu_raid before test: ${beforeDim}`);
        }

        const replies = [];
        for (const cmd of ["/raid test", "/raid test 12345"]) {
          const reply = await command(
            bot2,
            cmd,
            (t) =>
              /Unknown or incomplete command|不明または不完全なコマンド|permission|OPのみ|権限|sorry|許可|レイド|移動/i.test(
                t
              ),
            15_000
          );
          ctx.note(`${cmd} -> ${reply}`);
          if (/レイド.*移動|レイドP1/.test(reply)) {
            throw new Error(`non-OP ${BOT2} entered raid via ${cmd}: ${reply}`);
          }
          if (
            !/Unknown or incomplete command|不明または不完全なコマンド|permission|OPのみ|権限|sorry|許可/i.test(
              reply
            )
          ) {
            throw new Error(`expected permission denial for ${cmd}, got: ${reply}`);
          }
          replies.push(reply);
        }

        const afterDim = await rcon(`data get entity ${BOT2} Dimension`);
        if (afterDim.includes("fugu_raid")) {
          throw new Error(`${BOT2} world changed to fugu_raid: ${afterDim}`);
        }
        await ctx.shot(bot2, "raid-nonop-denied");
        return `denied both; dim=${afterDim}`;
      },
      90_000
    );

    // 5. /fugu claim 満杯時非隔離＆空き作成後の正常受取 (ECO-C10 / P0-1)
    await ctx.step(
      "/fugu claim 満杯非隔離と空き後受取",
      async () => {
        await rcon(`clear ${BOT1}`);
        await ctx.sleep(400);
        // 先行郵便があれば片付けて 0 件から検証する
        const preLines = await collectCommand(bot1, "/fugu claim", 3_000);
        ctx.note(`pre-claim: ${preLines.join(" | ")}`);
        await rcon(`clear ${BOT1}`);
        await until("bot1 inv empty", () => storageUsedCount(bot1) === 0, 10_000);

        const rewardKey = `b140-claim-${Date.now()}`;
        let entitlementId = "";
        await rcon(`op ${BOT1}`);
        try {
          const rewardReply = await command(
            bot1,
            `/fugu reward ${rewardKey}`,
            (t) => t.includes("reward ok") || t.includes("reward failed"),
            20_000
          );
          ctx.note(`reward -> ${rewardReply}`);
          if (!rewardReply.includes("reward ok")) {
            throw new Error(`/fugu reward failed: ${rewardReply}`);
          }
          const entMatch = rewardReply.match(/entitlement=([^\s]+)/);
          entitlementId = entMatch ? entMatch[1] : "";
          if (!entitlementId || entitlementId === "none") {
            throw new Error(`missing entitlement id in: ${rewardReply}`);
          }
        } finally {
          await rcon(`deop ${BOT1}`);
        }

        // 36枠をすべてスタック不可アイテムで埋める
        const gave = await rcon(`give ${BOT1} minecraft:wooden_shovel 36`);
        ctx.note(`fill inv: ${gave}`);
        await until("36 storage slots full", () => storageUsedCount(bot1) === 36, 10_000);

        const fullLines = await collectCommand(bot1, "/fugu claim", 3_500);
        const fullJoined = fullLines.join(" | ");
        ctx.note(`claim full -> ${fullJoined}`);
        if (!fullJoined.includes("inventory full")) {
          throw new Error(`expected inventory full abort, got: ${fullJoined}`);
        }
        if (fullJoined.includes("QUARANTINED")) {
          throw new Error(`full inventory claim was quarantined: ${fullJoined}`);
        }
        if (countItem(bot1, "diamond") !== 0) {
          throw new Error("diamond delivered into full inventory");
        }
        await ctx.shot(bot1, "claim-full-aborted");

        // 隔離されず AVAILABLE のまま残っていることを確認
        const midMailbox = await collectCommand(bot1, "/fugu mailbox", 2_500);
        const midJoined = midMailbox.join(" | ");
        ctx.note(`mailbox after full abort -> ${midJoined}`);
        if (midJoined.includes("mailbox empty") || !midJoined.includes(entitlementId)) {
          throw new Error(`entitlement ${entitlementId} missing/quarantined after full abort: ${midJoined}`);
        }

        // 空きを作って再 claim
        await rcon(`clear ${BOT1}`);
        await until("bot1 inv cleared", () => storageUsedCount(bot1) === 0, 10_000);

        const okLines = await collectCommand(bot1, "/fugu claim", 4_000);
        const okJoined = okLines.join(" | ");
        ctx.note(`claim recovered -> ${okJoined}`);
        if (!okJoined.includes("claimStatus=CLAIMED") || !okJoined.includes("受け取りました")) {
          throw new Error(`expected CLAIMED after clear, got: ${okJoined}`);
        }
        await until("diamond delivered", () => countItem(bot1, "diamond") >= 1, 10_000);
        const diamondCheck = await rcon(`execute if items entity ${BOT1} inventory.* minecraft:diamond`);
        const hotbarCheck = await rcon(`execute if items entity ${BOT1} hotbar.* minecraft:diamond`);
        if (!passed(diamondCheck) && !passed(hotbarCheck)) {
          throw new Error(`server inventory missing claimed diamond: ${diamondCheck} | ${hotbarCheck}`);
        }

        const emptyMailbox = await collectCommand(bot1, "/fugu mailbox", 2_500);
        const emptyJoined = emptyMailbox.join(" | ");
        ctx.note(`mailbox after claim -> ${emptyJoined}`);
        if (!emptyJoined.includes("mailbox empty")) {
          throw new Error(`mailbox not empty after claim: ${emptyJoined}`);
        }
        await ctx.shot(bot1, "claim-recovered-ok");
        return `entitlement=${entitlementId} full->aborted->recovered`;
      },
      150_000
    );

    // 6. SignShop 保護＆取引 (ECO-C14 / C15)
    await ctx.step(
      "SignShop保護＆取引",
      async () => {
        await ensureBalance(bot2, 50);
        await rcon(`deop ${BOT1}`);
        await rcon(`deop ${BOT2}`);

        let spot = null;
        for (const [x, y, z] of SHOP_SPOTS) {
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
        if (!spot) throw new Error("no clear spot for SignShop test");

        platform = { x1: spot.x - 3, y: spot.y - 1, z1: spot.z - 3, x2: spot.x + 3, z2: spot.z + 3 };
        await rcon(
          `execute in minecraft:overworld run fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:stone`
        );
        chest = { x: spot.x, y: spot.y, z: spot.z };
        const placedChest = await rcon(
          `execute in minecraft:overworld run setblock ${chest.x} ${chest.y} ${chest.z} minecraft:chest`
        );
        if (!/Changed the block/i.test(placedChest)) {
          throw new Error(`chest setblock failed: ${placedChest}`);
        }
        await rcon(`item replace block ${chest.x} ${chest.y} ${chest.z} container.0 with minecraft:oak_planks 1`);

        bot1.setQuickBarSlot(0);
        await ctx.sleep(250);
        await rcon(`clear ${BOT1}`);
        await rcon(`item replace entity ${BOT1} weapon.mainhand with minecraft:oak_planks 1`);
        await ctx.sleep(500);
        const heldPlanks = await rcon(`execute if items entity ${BOT1} weapon.mainhand minecraft:oak_planks`);
        if (!passed(heldPlanks)) {
          throw new Error(`${BOT1} mainhand missing oak_planks: ${heldPlanks}`);
        }

        const stands = [
          [2, 0],
          [-2, 0],
          [0, 2],
          [0, -2],
        ];
        let created = "";
        for (const [dx, dz] of stands) {
          const sx = chest.x + dx;
          const sz = chest.z + dz;
          await rcon(`execute in minecraft:overworld run tp ${BOT1} ${sx + 0.5} ${chest.y} ${sz + 0.5}`);
          await waitPos(bot1, sx + 0.5, chest.y, sz + 0.5);
          await bot1.lookAt(vec(bot1, chest.x + 0.5, chest.y + 0.5, chest.z + 0.5), true);
          await ctx.sleep(400);
          created = await command(
            bot1,
            "/fugushop create 10 販売",
            (t) => /店を作成しました|見てください|手に持って|空きがありません|既に店|価格が不正/.test(t)
          );
          ctx.note(`fugushop create (${sx},${sz}) -> ${created}`);
          if (created.includes("店を作成しました")) break;
          if (created.includes("既に店")) {
            await command(bot1, "/fugushop remove", (t) => /削除しました|見つかりません|見てください/.test(t));
          }
        }
        if (!created.includes("店を作成しました")) {
          throw new Error(`shop create failed: ${created}`);
        }
        shopReady = true;
        sign = await findSign(chest);
        if (!sign) throw new Error("sign not placed beside shop chest");

        // 看板ではない隣接 air ブロックを選ぶ
        const adjCandidates = [
          [1, 0],
          [-1, 0],
          [0, 1],
          [0, -1],
        ];
        let adj = null;
        let adjDir = null;
        for (const [dx, dz] of adjCandidates) {
          const cx = chest.x + dx;
          const cz = chest.z + dz;
          if (cx === sign.x && cz === sign.z) continue;
          const isAir = await rcon(
            `execute in minecraft:overworld if block ${cx} ${chest.y} ${cz} minecraft:air`
          );
          if (passed(isAir)) {
            adj = { x: cx, y: chest.y, z: cz };
            adjDir = { dx, dz };
            break;
          }
        }
        if (!adj) throw new Error("no adjacent air block beside shop chest");

        // 6a. 非オーナー・非OPが隣にチェストを置けない
        bot2.setQuickBarSlot(0);
        await ctx.sleep(250);
        await rcon(`clear ${BOT2}`);
        await rcon(`item replace entity ${BOT2} weapon.mainhand with minecraft:chest 1`);
        await ctx.sleep(500);
        const heldChest = await rcon(`execute if items entity ${BOT2} weapon.mainhand minecraft:chest`);
        if (!passed(heldChest)) {
          throw new Error(`${BOT2} mainhand missing chest: ${heldChest}`);
        }
        const standX = adj.x + adjDir.dx * 2 + 0.5;
        const standZ = adj.z + adjDir.dz * 2 + 0.5;
        await rcon(`execute in minecraft:overworld run tp ${BOT2} ${standX} ${chest.y} ${standZ}`);
        await waitPos(bot2, standX, chest.y, standZ);
        await until(
          "bot2 sees platform & chest",
          () => {
            const c = bot2.blockAt(vec(bot2, chest.x, chest.y, chest.z));
            const b = bot2.blockAt(vec(bot2, adj.x, adj.y - 1, adj.z));
            return c && c.name.includes("chest") && b && b.name === "stone";
          },
          10_000
        );
        await until("bot2 holds chest", () => countItem(bot2, "chest") >= 1, 8_000);

        await bot2.lookAt(vec(bot2, adj.x + 0.5, adj.y, adj.z + 0.5), true);
        await ctx.sleep(300);
        const placeBlockedPromise = ctx.bots.waitMessage(
          bot2,
          (t) => strip(t).includes("他人の店のチェストの隣にチェストは置けません"),
          10_000
        );
        placeSeq += 1;
        bot2._client.write("block_place", {
          hand: "main_hand",
          location: vec(bot2, adj.x, adj.y - 1, adj.z),
          direction: 1,
          cursorX: 0.5,
          cursorY: 1.0,
          cursorZ: 0.5,
          insideBlock: false,
          worldBorderHit: false,
          sequence: placeSeq,
        });
        const placeBlocked = strip(await placeBlockedPromise);
        ctx.note(`adjacent chest place -> ${placeBlocked}`);
        const stillAir = await rcon(
          `execute in minecraft:overworld if block ${adj.x} ${adj.y} ${adj.z} minecraft:air`
        );
        if (!passed(stillAir)) {
          throw new Error(`adjacent chest was placed despite protection: ${stillAir}`);
        }

        // 6b. 非オーナーが店舗チェストを右クリックしても開かない
        await rcon(`clear ${BOT2}`);
        await ctx.sleep(300);
        let chestOpened = false;
        const onUnexpectedOpen = () => {
          chestOpened = true;
        };
        bot2.on("windowOpen", onUnexpectedOpen);
        try {
          const chestBlock = bot2.blockAt(vec(bot2, chest.x, chest.y, chest.z));
          await bot2.lookAt(chestBlock.position.offset(0.5, 0.5, 0.5), true);
          await ctx.sleep(300);
          const rclickPromise = ctx.bots.waitMessage(
            bot2,
            (t) => strip(t).includes("左クリックで取引"),
            10_000
          );
          placeSeq += 1;
          bot2._client.write("block_place", {
            hand: "main_hand",
            location: chestBlock.position,
            direction: 1,
            cursorX: 0.5,
            cursorY: 0.5,
            cursorZ: 0.5,
            insideBlock: false,
            worldBorderHit: false,
            sequence: placeSeq,
          });
          const rclickMsg = strip(await rclickPromise);
          ctx.note(`right-click chest -> ${rclickMsg}`);
          await ctx.sleep(800);
          if (chestOpened || bot2.currentWindow) {
            throw new Error("non-owner opened protected shop chest via right-click");
          }
        } finally {
          bot2.removeListener("windowOpen", onUnexpectedOpen);
        }
        await ctx.shot(bot2, "signshop-protected");

        // 6c. 非オーナーが左クリックで取引成立することを確認
        const chestBlock = bot2.blockAt(vec(bot2, chest.x, chest.y, chest.z));
        const buyerMark = chatLines(bot2).length;
        const ownerMark = chatLines(bot1).length;
        await leftClick(bot2, chestBlock, "packet");
        let bought = null;
        try {
          bought = await until(
            "signshop buy chat",
            () => chatLines(bot2).slice(buyerMark).find((l) => l.includes("購入:")),
            12_000
          );
        } catch {
          await leftClick(bot2, chestBlock, "dig");
          bought = await until(
            "signshop buy chat retry",
            () => chatLines(bot2).slice(buyerMark).find((l) => l.includes("購入:")),
            12_000
          );
        }
        const sold = await until(
          "signshop sale chat",
          () => chatLines(bot1).slice(ownerMark).find((l) => l.includes("売上:")),
          8_000
        );
        await until("buyer received oak_planks", () => countItem(bot2, "oak_planks") >= 1, 8_000);
        return `placeBlocked + rclickBlocked + trade(${bought} | ${sold})`;
      },
      150_000
    );
  } finally {
    if (luckEnabled && bot1) {
      try {
        await rcon(`op ${BOT1}`);
        await command(bot1, "/slot luck off", (t) => t.includes("本番") || t.includes("解除") || t.includes("テスト"));
      } catch (err) {
        ctx.note(`finally luck off: ${err.message}`);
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
      await closeIfOpen(bot1);
      await closeIfOpen(bot2);
    } catch {
      // ignore
    }
    if (shopReady && bot1 && chest) {
      try {
        await rcon(`execute in minecraft:overworld run tp ${BOT1} ${chest.x + 2.5} ${chest.y} ${chest.z + 0.5}`);
        await ctx.sleep(400);
        if (bot1.entity) {
          await bot1.lookAt(vec(bot1, chest.x + 0.5, chest.y + 0.5, chest.z + 0.5), true);
        }
        const removed = await command(
          bot1,
          "/fugushop remove",
          (t) => /削除しました|見つかりません|見てください/.test(t),
          15_000
        );
        ctx.note(`finally fugushop remove: ${removed}`);
      } catch (err) {
        ctx.note(`finally fugushop remove failed: ${err.message}`);
      }
    }
    try {
      if (forceload) {
        await rcon(`execute in minecraft:overworld run forceload add ${forceload.x} ${forceload.z}`);
        await ctx.sleep(300);
      }
      if (chest) {
        await rcon(
          `execute in minecraft:overworld positioned ${chest.x} ${chest.y} ${chest.z} run kill @e[type=minecraft:item_display,distance=..4]`
        );
        await rcon(
          `execute in minecraft:overworld positioned ${chest.x} ${chest.y} ${chest.z} run kill @e[type=minecraft:text_display,distance=..4]`
        );
        await rcon(`execute in minecraft:overworld run setblock ${chest.x} ${chest.y} ${chest.z} minecraft:air`);
      }
      if (sign) {
        await rcon(`execute in minecraft:overworld run setblock ${sign.x} ${sign.y} ${sign.z} minecraft:air`);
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
