// B-132 (Phase 2): FuguCombat reborn P2 live verification.
// Covers: unified 29-node passive tree & out-of-combat respec, /js1 combat-mode block,
// SkillForge lock + bulk common + promote + reroll + craftult + Lv5 evolution,
// training dummy elemental reaction hologram, and combo macro execution.
// Player chat commands stay 11 seconds apart (command-spam-threshold-seconds=10).

export const budgetMs = 9 * 60 * 1000;

const BOT = "fugubot1";
const COMMAND_GAP_MS = 11_000;
const DUMMY_TAG = "fugu_combat_training_dummy";

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

function unescapeSlashes(text) {
  return String(text ?? "").replace(/\\u([0-9a-fA-F]{4})/g, (_, hex) =>
    String.fromCharCode(Number.parseInt(hex, 16))
  );
}

function textOf(value) {
  if (value == null) return "";
  if (typeof value === "string") return value;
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
  if (Array.isArray(item.customLore)) parts.push(item.customLore.map(textOf).join(" "));
  return unescapeSlashes(strip(parts.join(" ")));
}

function plainText(value) {
  if (value == null) return "";
  if (typeof value === "string") {
    const trimmed = value.trim();
    if (
      (trimmed.startsWith("{") && trimmed.endsWith("}")) ||
      (trimmed.startsWith("[") && trimmed.endsWith("]")) ||
      (trimmed.startsWith('"') && trimmed.endsWith('"'))
    ) {
      try {
        const parsed = JSON.parse(trimmed);
        if ((parsed && typeof parsed === "object") || typeof parsed === "string") {
          return plainText(parsed);
        }
      } catch {
        // plain string
      }
    }
    return value;
  }
  if (Array.isArray(value)) {
    return value.map(plainText).join("");
  }
  if (typeof value === "object") {
    if ("text" in value || "extra" in value) {
      return `${plainText(value.text)}${plainText(value.extra)}`;
    }
    if ("value" in value) {
      return plainText(value.value);
    }
    return "";
  }
  return String(value);
}

function windowTitle(window) {
  return unescapeSlashes(strip(plainText(window && window.title)));
}

function isSkillForgeListTitle(title) {
  return title === "スキル鍛冶" || (title.includes("スキル鍛冶") && !title.includes("スキル鍛冶:"));
}

function findSlotByBlob(window, predicate, from = 0, to = 45) {
  const slots = (window && window.slots) || [];
  const end = Math.min(to, slots.length);
  for (let i = from; i < end; i += 1) {
    if (slots[i] && predicate(itemBlob(slots[i]), slots[i], i)) return i;
  }
  return -1;
}

function slotSummary(window, from = 0, to = 54) {
  const slots = (window && window.slots) || [];
  const end = Math.min(to, slots.length);
  const out = [];
  for (let i = from; i < end; i += 1) {
    if (slots[i]) out.push(`${i}:${slots[i].name}:${itemBlob(slots[i]).slice(0, 48)}`);
  }
  return out.join(" | ") || "(empty)";
}

function number(reply) {
  const match = /:\s*(-?[0-9]+(?:\.[0-9]+)?)f?/.exec(String(reply ?? ""));
  return match ? Number(match[1]) : NaN;
}

async function rcon(ctx, command) {
  return strip(await ctx.rcon.command(command));
}

async function entityHealth(ctx, tag) {
  return number(
    await rcon(
      ctx,
      `execute at ${BOT} run data get entity @e[tag=${tag},limit=1] Health`
    )
  );
}

function parseCombatStatus(line) {
  const clean = strip(line);
  const job = (/ジョブ:([^/\s]+)/.exec(clean) || [])[1] ?? null;
  const mode = (/モード:([^/\s]+)/.exec(clean) || [])[1] ?? null;
  const proofs = Number((/証:(\d+)/.exec(clean) || [])[1]);
  const storage = Number((/仮想倉庫:(\d+)/.exec(clean) || [])[1]);
  const paper = Number((/紙:(\d+)/.exec(clean) || [])[1]);
  return { raw: clean, job, mode, proofs, storage, paper };
}

function parsePassiveStatus(line) {
  const clean = strip(line);
  const spMatch = /SP:\s*(\d+)\/(\d+)\s*\(消費\s*(\d+)\)/.exec(clean);
  const xpMatch = /戦闘XP:\s*(\d+)/.exec(clean);
  const nodeMatch = /習得:\s*(\d+)\/(\d+)/.exec(clean);
  if (!spMatch || !xpMatch || !nodeMatch) {
    throw new Error(`unexpected passives status: ${clean}`);
  }
  return {
    raw: clean,
    avail: Number(spMatch[1]),
    total: Number(spMatch[2]),
    spent: Number(spMatch[3]),
    combatXp: Number(xpMatch[1]),
    unlocked: Number(nodeMatch[1]),
    maxNodes: Number(nodeMatch[2]),
  };
}

async function waitBlock(ctx, bot, x, y, z, expectName, timeoutMs = 6_000) {
  const Vec = bot.entity.position.constructor;
  const pos = new Vec(x, y, z);
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    const block = bot.blockAt(pos);
    if (block && block.name === expectName) return block;
    await ctx.sleep(150);
  }
  const actual = bot.blockAt(pos);
  throw new Error(
    `block (${x},${y},${z}) expected ${expectName}, got ${actual ? actual.name : "none"}`
  );
}

async function waitInventoryItem(ctx, bot, itemName, timeoutMs = 5_000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    const found = bot.inventory.items().find((item) => item.name === itemName);
    if (found) return found;
    await ctx.sleep(150);
  }
  const names = bot.inventory
    .items()
    .map((i) => `${i.name}@${i.slot}`)
    .join(",");
  throw new Error(`item ${itemName} missing in inventory (${names || "empty"})`);
}

async function equipHotbar(ctx, bot, itemName) {
  const item = await waitInventoryItem(ctx, bot, itemName);
  if (item.slot < 36 || item.slot > 44) {
    throw new Error(`item ${itemName} not in hotbar (slot=${item.slot})`);
  }
  bot.setQuickBarSlot(item.slot - 36);
  const deadline = Date.now() + 3_000;
  while (Date.now() < deadline) {
    const held = await rcon(ctx, `data get entity ${BOT} SelectedItem.id`);
    if (held.includes(`minecraft:${itemName}`)) return item;
    await ctx.sleep(150);
  }
  throw new Error(`server SelectedItem did not switch to ${itemName}`);
}

async function waitDummySpawned(ctx, bot, timeoutMs = 6_000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    const uuidReply = await rcon(
      ctx,
      `execute at ${BOT} run data get entity @e[tag=${DUMMY_TAG},limit=1] UUID`
    );
    const entity = Object.values(bot.entities).find(
      (e) =>
        e &&
        e !== bot.entity &&
        e.name === "armor_stand" &&
        e.position.distanceTo(bot.entity.position) < 10
    );
    if (uuidReply.includes("[I;") && entity) {
      return { uuidReply, entity };
    }
    await ctx.sleep(200);
  }
  throw new Error("training dummy entity did not spawn");
}

export async function run(ctx) {
  let bot = null;
  let opped = false;
  let lastCommandAt = 0;
  let placeSeq = 0;

  async function waitCommandGap() {
    const wait = lastCommandAt + COMMAND_GAP_MS - Date.now();
    if (wait > 0) await ctx.sleep(wait);
  }

  async function sendCommand(command, predicate = null, timeoutMs = 15_000) {
    await waitCommandGap();
    lastCommandAt = Date.now();
    if (!predicate) {
      bot.chat(command);
      await ctx.sleep(600);
      return "";
    }
    const seen = [];
    const onMsg = (message) => seen.push(strip(message));
    bot.on("messagestr", onMsg);
    const heard = ctx.bots.waitMessage(bot, (line) => predicate(strip(line)), timeoutMs);
    bot.chat(command);
    try {
      return strip(await heard);
    } catch (err) {
      throw new Error(`${command}: ${err.message}; saw=${seen.join(" | ") || "(none)"}`);
    } finally {
      bot.removeListener("messagestr", onMsg);
    }
  }

  function waitWindow(timeoutMs = 12_000) {
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        bot.removeListener("windowOpen", onOpen);
        reject(new Error("windowOpen timeout"));
      }, timeoutMs);
      function onOpen(window) {
        clearTimeout(timer);
        resolve(window);
      }
      bot.once("windowOpen", onOpen);
    });
  }

  async function openCommandGui(command, titleCheck) {
    await waitCommandGap();
    lastCommandAt = Date.now();
    const pending = waitWindow(15_000);
    bot.chat(command);
    const win = await pending;
    const title = windowTitle(win);
    if (titleCheck && !titleCheck(title)) {
      throw new Error(`${command} opened unexpected window: ${title}`);
    }
    await ctx.sleep(150);
    return win;
  }

  async function clickTransition(slot, chatPredicate = null, titleCheck = null) {
    const winPending = waitWindow(12_000);
    const seen = [];
    const onMsg = (message) => seen.push(strip(message));
    let chatPending = Promise.resolve("");
    if (chatPredicate) {
      bot.on("messagestr", onMsg);
      chatPending = ctx.bots.waitMessage(bot, (line) => chatPredicate(strip(line)), 12_000);
    }
    bot.clickWindow(slot, 0, 0).catch(() => {});
    try {
      const [win, msg] = await Promise.all([winPending, chatPending]);
      const title = windowTitle(win);
      if (titleCheck && !titleCheck(title)) {
        throw new Error(`click slot ${slot} opened unexpected window: ${title}`);
      }
      await ctx.sleep(150);
      return { win, msg: strip(msg) };
    } catch (err) {
      throw new Error(
        `GUI click slot=${slot}: ${err.message}; saw=${seen.join(" | ") || "(none)"}`
      );
    } finally {
      if (chatPredicate) {
        bot.removeListener("messagestr", onMsg);
      }
    }
  }

  async function closeGui() {
    if (!bot || !bot.currentWindow) return;
    try {
      bot.closeWindow(bot.currentWindow);
    } catch {
      // already closed
    }
    const deadline = Date.now() + 2_000;
    while (bot.currentWindow && Date.now() < deadline) {
      await ctx.sleep(50);
    }
  }

  try {
    await ctx.step(
      "join_and_setup",
      async () => {
        bot = await ctx.bots.join(BOT, 90_000);
        opped = true;
        await rcon(ctx, `op ${BOT}`);
        await rcon(ctx, `gamemode survival ${BOT}`);
        await rcon(ctx, `clear ${BOT}`);
        await rcon(ctx, `effect clear ${BOT}`);
        await rcon(ctx, `effect give ${BOT} resistance 600 4 true`);
        await rcon(ctx, `effect give ${BOT} regeneration 600 2 true`);
        await rcon(ctx, "forceload add 9990 9990 10010 10010");
        await rcon(ctx, "fill 9990 149 9990 10010 149 10010 minecraft:stone");
        await rcon(ctx, "fill 9990 150 9990 10010 155 10010 minecraft:air");
        await rcon(ctx, `tp ${BOT} 10000.5 150 10000.5 0 0`);
        await ctx.sleep(400);
        await rcon(ctx, `kill @e[tag=${DUMMY_TAG}]`);
        await rcon(ctx, `execute at ${BOT} run kill @e[type=!player,distance=..30]`);

        const classReply = await sendCommand(
          "/class hunter",
          (text) => text.includes("戦闘ジョブ") || text.includes("ハンター")
        );
        const statusReply = await sendCommand(
          "/combat status",
          (text) => text.includes("[Combat]") && text.includes("仮想倉庫:")
        );
        const status = parseCombatStatus(statusReply);
        if (status.job !== "ハンター") {
          throw new Error(`expected job ハンター, got: ${status.raw}`);
        }
        if (!Number.isFinite(status.storage) || status.storage < 4) {
          throw new Error(`expected virtual storage >= 4, got: ${status.raw}`);
        }
        return `${classReply} | ${status.raw}`;
      },
      120_000
    );

    await ctx.step(
      "unified_tree_and_respec",
      async () => {
        const xpReply = await sendCommand(
          "/combat xp add 5000",
          (text) => text.includes("戦闘XP +5000") && text.includes("残SP:")
        );
        let pStatus = parsePassiveStatus(
          await sendCommand(
            "/passives status",
            (text) => text.includes("[パッシブ]") && text.includes("消費 ")
          )
        );
        if (pStatus.maxNodes !== 29) {
          throw new Error(`expected 29 passive nodes, got: ${pStatus.raw}`);
        }
        if (pStatus.combatXp < 5000 || pStatus.total < 10) {
          throw new Error(`expected combatXp>=5000 and total SP>=10: ${pStatus.raw}`);
        }
        if (pStatus.spent > 0 || pStatus.unlocked > 0) {
          const preReset = await sendCommand(
            "/passives reset",
            (text) => text.includes("リセットしました")
          );
          ctx.note(`pre-reset existing passives: ${preReset}`);
        }

        for (const [nodeId, expectName] of [
          ["hunter_quick", "疾風装填"],
          ["hunter_ranged", "遠距離熟練"],
          ["hunter_crit", "急所見切り"],
          ["hunter_sniper", "精密狙撃"],
        ]) {
          const reply = await sendCommand(
            `/passives unlock ${nodeId}`,
            (text) => text.includes(expectName) && text.includes("習得しました")
          );
          if (!reply.includes("習得しました")) {
            throw new Error(`unlock ${nodeId} failed: ${reply}`);
          }
        }

        const exclusiveReply = await sendCommand(
          "/passives unlock hunter_barrage",
          (text) => text.includes("排他分岐") || text.includes("習得しました")
        );
        if (!exclusiveReply.includes("排他分岐") || exclusiveReply.includes("習得しました")) {
          throw new Error(`expected exclusive rejection for hunter_barrage, got: ${exclusiveReply}`);
        }

        const keystoneReply = await sendCommand(
          "/passives unlock hunter_ks_deadeye",
          (text) => text.includes("死線の射手") && text.includes("習得しました")
        );

        const resetReply = await sendCommand(
          "/passives reset",
          (text) => text.includes("パッシブを全てリセットしました")
        );
        if (!resetReply.includes("返還SP:")) {
          throw new Error(`unexpected respec message: ${resetReply}`);
        }

        pStatus = parsePassiveStatus(
          await sendCommand(
            "/passives status",
            (text) => text.includes("[パッシブ]") && text.includes("消費 ")
          )
        );
        if (pStatus.spent !== 0 || pStatus.unlocked !== 0 || pStatus.avail !== pStatus.total) {
          throw new Error(`respec did not refund all SP: ${pStatus.raw}`);
        }

        const atk01Reply = await sendCommand(
          "/passives unlock ATK01",
          (text) => text.includes("鋭利") && text.includes("習得しました")
        );
        await sendCommand("/combat mode combat");
        const js1Reply = await sendCommand(
          "/js1",
          (text) => text.includes("[JobSkill]") && text.includes("戦闘モード中")
        );
        if (!js1Reply.includes("戦闘モード中は生活職スキルを使えません")) {
          throw new Error(`/js1 was not rejected in combat mode: ${js1Reply}`);
        }

        return `${xpReply} | ${keystoneReply} | ${resetReply} | ${atk01Reply} | ${js1Reply}`;
      },
      210_000
    );

    await ctx.step(
      "forge_expansion_and_evolutions",
      async () => {
        for (const gift of [
          "hunter_net 1 common nostats",
          "hunter_net 1 common nostats",
          "hunter_blast 5 rare nostats",
        ]) {
          const giveReply = await sendCommand(
            `/elite give ${gift}`,
            (text) => text.includes("付与") || text.includes("失敗") || text.includes("未知")
          );
          if (!giveReply.includes("付与")) {
            throw new Error(`elite give ${gift} failed: ${giveReply}`);
          }
        }

        const migrateReply = await sendCommand(
          "/combat migrate",
          (text) => text.includes("取り込")
        );
        if (!migrateReply.includes("仮想倉庫へ取り込みました")) {
          throw new Error(`migrate failed: ${migrateReply}`);
        }

        const proofReply = await sendCommand(
          "/elite proofs 50",
          (text) => text.includes("狩人の証")
        );
        if (!proofReply.includes("50")) {
          throw new Error(`proofs setup failed: ${proofReply}`);
        }

        let win = await openCommandGui("/skillforge", isSkillForgeListTitle);

        // 1. Lock one common hunter_net
        const netToLockSlot = findSlotByBlob(
          win,
          (blob) => blob.includes("投網") && blob.includes("コモン") && !blob.includes("[保護]")
        );
        if (netToLockSlot < 0) {
          throw new Error(`unlocked common 投網 not found: ${slotSummary(win)}`);
        }
        ({ win } = await clickTransition(netToLockSlot, null, (t) => t.includes("スキル鍛冶:")));
        const lockRes = await clickTransition(
          15,
          (text) => text.includes("ロックしました"),
          (t) => t.includes("スキル鍛冶:")
        );
        win = lockRes.win;
        if (!itemBlob(win.slots[15]).includes("ロック中")) {
          throw new Error(`lock toggle did not persist in detail UI: ${itemBlob(win.slots[15])}`);
        }
        ({ win } = await clickTransition(16, null, isSkillForgeListTitle));

        // 2. Bulk dismantle common while locked 投網 stays protected
        if (!win.slots[46] || win.slots[46].name !== "shears") {
          throw new Error(`bulk common button unavailable: ${itemBlob(win.slots[46])}`);
        }
        ({ win } = await clickTransition(46, null, (t) => t.includes("コモン一括分解の確認")));
        const bulkRes = await clickTransition(
          11,
          (text) => text.includes("一括分解:"),
          isSkillForgeListTitle
        );
        win = bulkRes.win;
        const lockedNetAfterBulk = findSlotByBlob(
          win,
          (blob) => blob.includes("投網") && blob.includes("コモン") && blob.includes("[保護]")
        );
        if (lockedNetAfterBulk < 0) {
          throw new Error(`locked 投網 missing after bulk common: ${slotSummary(win)}`);
        }
        const unlockedCommonAfterBulk = findSlotByBlob(
          win,
          (blob) => blob.includes("投網") && blob.includes("コモン") && !blob.includes("[保護]")
        );
        if (unlockedCommonAfterBulk >= 0) {
          throw new Error(`extra unlocked common 投網 remained after bulk common: ${slotSummary(win)}`);
        }

        // 3. Promote locked 投網 (Common -> Rare) + 4. Reroll substat #1
        ({ win } = await clickTransition(lockedNetAfterBulk, null, (t) => t.includes("スキル鍛冶:")));
        const promoteRes = await clickTransition(
          11,
          (text) => text.includes("昇格:"),
          (t) => t.includes("スキル鍛冶:")
        );
        win = promoteRes.win;
        if (!promoteRes.msg.includes("レア")) {
          throw new Error(`promote did not upgrade to レア: ${promoteRes.msg}`);
        }
        if (!win.slots[19] || win.slots[19].name !== "amethyst_shard") {
          throw new Error(`reroll slot 19 missing after promote: ${slotSummary(win, 0, 27)}`);
        }
        const rerollRes = await clickTransition(
          19,
          (text) => text.includes("再抽選:"),
          (t) => t.includes("スキル鍛冶:")
        );
        win = rerollRes.win;
        ({ win } = await clickTransition(16, null, isSkillForgeListTitle));

        // 5. Craft Epic Ult (cost 15 proofs)
        if (!win.slots[51] || win.slots[51].name !== "nether_star") {
          throw new Error(`craftult button unavailable: ${itemBlob(win.slots[51])}`);
        }
        ({ win } = await clickTransition(51, null, (t) => t.includes("エピック必殺の鍛造確認")));
        const craftRes = await clickTransition(
          11,
          (text) => text.includes("鍛造:") && text.includes("百獣の斉射"),
          isSkillForgeListTitle
        );
        win = craftRes.win;
        const epicUltSlot = findSlotByBlob(
          win,
          (blob) => blob.includes("エピック") && blob.includes("百獣の斉射")
        );
        if (epicUltSlot < 0) {
          throw new Error(`crafted Epic Ult missing from list: ${slotSummary(win)}`);
        }

        // 6. Evolve Lv5 炸裂矢 -> 連環爆矢
        const blastLv5Slot = findSlotByBlob(
          win,
          (blob) => blob.includes("炸裂矢") && blob.includes("Lv.5") && !blob.includes("進化済み")
        );
        if (blastLv5Slot < 0) {
          throw new Error(`unevolved 炸裂矢 Lv.5 not found: ${slotSummary(win)}`);
        }
        ({ win } = await clickTransition(blastLv5Slot, null, (t) => t.includes("スキル鍛冶:")));
        if (!win.slots[12] || win.slots[12].name !== "nether_star") {
          throw new Error(`evolve button unavailable for 炸裂矢 Lv.5: ${slotSummary(win, 0, 27)}`);
        }
        const evolveRes = await clickTransition(
          12,
          (text) => text.includes("進化:") && text.includes("連環爆矢"),
          (t) => t.includes("連環爆矢")
        );
        win = evolveRes.win;
        if (!itemBlob(win.slots[13]).includes("連環爆矢")) {
          throw new Error(`evolved preview does not show 連環爆矢: ${itemBlob(win.slots[13])}`);
        }
        await closeGui();

        return `${lockRes.msg} | ${bulkRes.msg} | ${promoteRes.msg} | ${rerollRes.msg} | ${craftRes.msg} | ${evolveRes.msg}`;
      },
      120_000
    );

    await ctx.step(
      "dummy_elemental_reactions",
      async () => {
        await rcon(ctx, `clear ${BOT}`);
        await rcon(ctx, `give ${BOT} minecraft:diamond_sword`);
        await rcon(ctx, `tp ${BOT} 10000.5 150 10000.5 0 0`);
        await ctx.sleep(250);

        // B-238 fixture: /combat dummy is a paid two-step purchase; fixtures use the
        // RCON admin grant instead (free distribution, fugu.combat.admin console path).
        await rcon(ctx, "combat admin dummy-backfill-scan");
        // B-238: dummy-backfill-scan walks unloaded chunks asynchronously, so
        // an immediate `combat admin dummy` is fail-closed until the scan
        // completes. Retry the grant for up to 45s (2s arrival wait per try);
        // only an explicit refusal in the sync reply aborts immediately.
        const dummyDeadline = Date.now() + 45_000;
        let dummyGranted = false;
        while (Date.now() < dummyDeadline && !dummyGranted) {
          if (bot.inventory.items().some((item) => item && item.name === "armor_stand")) {
            dummyGranted = true;
            break;
          }
          const dummyReply = await rcon(ctx, `combat admin dummy ${BOT}`);
          ctx.note(`admin dummy -> ${dummyReply}`);
          // grantAdminDummyIfWithinLimit is async: the sync RCON reply is "" while
          // the ownership count -> main-thread grant is in flight, so only an
          // explicit refusal is an error; await the item arrival itself.
          if (/できません|失敗|見つかりません|上限|OPのみ/.test(dummyReply)) {
            throw new Error(`admin dummy grant failed: ${dummyReply}`);
          }
          try {
            await waitInventoryItem(ctx, bot, "armor_stand", 2_000);
            dummyGranted = true;
          } catch {
            // Scan still in flight (fail-closed, no item): retry the grant.
          }
        }
        if (!dummyGranted) {
          throw new Error("item armor_stand missing in inventory after 45s of combat admin dummy retries");
        }
        await equipHotbar(ctx, bot, "armor_stand");
        const block = await waitBlock(ctx, bot, 10000, 149, 10003, "stone");
        await bot.lookAt(block.position.offset(0.5, 1.0, 0.5), true);
        await ctx.sleep(200);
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
        const { entity: dummy } = await waitDummySpawned(ctx, bot);

        const soulReply = await sendCommand(
          "/elite souls 100",
          (text) => text.includes("ソウル")
        );
        if (!soulReply.includes("100")) {
          throw new Error(`souls setup failed: ${soulReply}`);
        }

        // Configure slots 1=連環爆矢(hunter_blast, FIRE), 2=連射(hunter_rapid, LIGHTNING), 3=狩人の印(hunter_mark, DARK)
        let loadoutWin = await openCommandGui("/loadout", (t) => t.includes("ロードアウト"));
        for (const guiSlot of [10, 11, 12, 13, 14, 15]) {
          if (loadoutWin.slots[guiSlot] && !itemBlob(loadoutWin.slots[guiSlot]).includes("空きスロット")) {
            ({ win: loadoutWin } = await clickTransition(
              guiSlot,
              null,
              (t) => t.includes("ロードアウト")
            ));
          }
        }
        for (const label of ["連環爆矢", "連射", "狩人の印"]) {
          const ownedSlot = findSlotByBlob(
            loadoutWin,
            (blob) => blob.includes("所持:") && blob.includes(label),
            28,
            44
          );
          if (ownedSlot < 0) {
            throw new Error(`owned skill ${label} not found in loadout: ${slotSummary(loadoutWin, 28, 44)}`);
          }
          ({ win: loadoutWin } = await clickTransition(
            ownedSlot,
            (text) => text.includes("にセット:"),
            (t) => t.includes("ロードアウト")
          ));
        }
        if (
          !itemBlob(loadoutWin.slots[10]).includes("連環爆矢") ||
          !itemBlob(loadoutWin.slots[11]).includes("連射") ||
          !itemBlob(loadoutWin.slots[12]).includes("狩人の印")
        ) {
          throw new Error(`unexpected loadout slots 1-3: ${slotSummary(loadoutWin, 10, 16)}`);
        }
        await closeGui();

        // Give a paper hunter_rapid so FIRE (/fuguskill 1) + LIGHTNING (block_place paper) land < 1s apart
        const rapidPaperReply = await sendCommand(
          "/elite give hunter_rapid 1 common nostats",
          (text) => text.includes("付与")
        );
        if (!rapidPaperReply.includes("付与")) {
          throw new Error(`give hunter_rapid paper failed: ${rapidPaperReply}`);
        }

        await rcon(ctx, "setblock 10000 151 10004 minecraft:stone");
        await rcon(ctx, `item replace entity ${BOT} weapon.offhand with minecraft:diamond_sword`);
        await rcon(ctx, `tp ${BOT} 10000.5 150 10000.5 0 0`);
        await waitBlock(ctx, bot, 10000, 151, 10004, "stone");

        await waitCommandGap();
        await equipHotbar(ctx, bot, "diamond_sword");
        await bot.lookAt(dummy.position.offset(0, 1.0, 0), true);
        await ctx.sleep(150);
        lastCommandAt = Date.now();
        bot.chat("/fuguskill 1");
        await ctx.sleep(700);

        await equipHotbar(ctx, bot, "paper");
        await bot.lookAt(dummy.position.offset(0, 1.0, 0), true);
        await ctx.sleep(100);
        placeSeq += 1;
        bot._client.write("block_place", {
          hand: "main_hand",
          location: { x: 10000, y: 151, z: 10004 },
          direction: 2,
          cursorX: 0.5,
          cursorY: 0.5,
          cursorZ: 0.0,
          insideBlock: false,
          worldBorderHit: false,
          sequence: placeSeq,
        });

        await ctx.sleep(1_500);
        await rcon(ctx, "setblock 10000 151 10004 minecraft:air");
        await rcon(ctx, `clear ${BOT} minecraft:paper`);
        await rcon(ctx, `item replace entity ${BOT} weapon.offhand with minecraft:air`);
        await equipHotbar(ctx, bot, "diamond_sword");

        const existsReply = await rcon(
          ctx,
          `execute at ${BOT} if entity @e[tag=${DUMMY_TAG},distance=..12]`
        );
        if (!/passed/i.test(existsReply)) {
          throw new Error(`dummy was destroyed or missing: ${existsReply}`);
        }
        const dummyHp = await entityHealth(ctx, DUMMY_TAG);
        if (dummyHp !== 1024) {
          throw new Error(`expected dummy Health=1024, got: ${dummyHp}`);
        }
        const customNameRaw = await rcon(
          ctx,
          `execute at ${BOT} run data get entity @e[tag=${DUMMY_TAG},limit=1] CustomName`
        );
        const reactionMatch = /反応\s*([1-9]\d*)/.exec(customNameRaw);
        if (!reactionMatch) {
          throw new Error(`dummy reaction count >= 1 missing in hologram: ${customNameRaw}`);
        }

        await bot.lookAt(dummy.position.offset(0, 1.1, 0), true);
        await ctx.sleep(400);
        await ctx.shot(bot, "01-dummy-reaction");
        return `dummy hp=${dummyHp} reaction=${reactionMatch[1]} name=${customNameRaw}`;
      },
      120_000
    );

    await ctx.step(
      "combo_macro",
      async () => {
        const setReply = await sendCommand(
          "/combat macro set 1 2 3",
          (text) => text.includes("マクロを設定しました") && text.includes("[1, 2, 3]")
        );
        const showReply = await sendCommand(
          "/combat macro show",
          (text) => text.includes("[マクロ]") && text.includes("[1, 2, 3]")
        );

        const { entity: dummy } = await waitDummySpawned(ctx, bot);
        await rcon(ctx, `tp ${BOT} 10000.5 150 10000.5 0 0`);
        await equipHotbar(ctx, bot, "diamond_sword");
        await waitCommandGap();
        await bot.lookAt(dummy.position.offset(0, 1.0, 0), true);
        await ctx.sleep(150);
        lastCommandAt = Date.now();
        bot.chat("/combat macro run");

        await ctx.sleep(2_200);
        const dummyHp = await entityHealth(ctx, DUMMY_TAG);
        if (dummyHp !== 1024) {
          throw new Error(`expected dummy Health=1024 after macro, got: ${dummyHp}`);
        }
        const effectsRaw = await rcon(
          ctx,
          `execute at ${BOT} run data get entity @e[tag=${DUMMY_TAG},limit=1] active_effects`
        );
        const customNameRaw = await rcon(
          ctx,
          `execute at ${BOT} run data get entity @e[tag=${DUMMY_TAG},limit=1] CustomName`
        );
        if (!effectsRaw.includes("glowing") && !/DPS\s+[0-9]+/.test(customNameRaw)) {
          throw new Error(`macro execution did not hit dummy: effects=${effectsRaw} name=${customNameRaw}`);
        }

        await bot.lookAt(dummy.position.offset(0, 1.1, 0), true);
        await ctx.sleep(400);
        await ctx.shot(bot, "02-combo-macro");
        return `${setReply} | ${showReply} | hp=${dummyHp} name=${customNameRaw}`;
      },
      90_000
    );

    await ctx.step(
      "cleanup",
      async () => {
        await closeGui();
        await rcon(ctx, `kill @e[tag=${DUMMY_TAG}]`);
        await rcon(ctx, `execute at ${BOT} run kill @e[type=!player,distance=..30]`);
        await rcon(ctx, "setblock 10000 151 10004 minecraft:air");
        await rcon(ctx, `clear ${BOT}`);
        await rcon(ctx, "forceload remove 9990 9990 10010 10010");
        await sendCommand("/loadout set 1 hunter_rapid", (text) => text.includes("hunter_rapid"));
        await sendCommand("/loadout set 4 hunter_ult", (text) => text.includes("hunter_ult"));
        await rcon(ctx, `deop ${BOT}`);
        opped = false;
        return "cleaned dummy, mobs, arena blocks, forceload, restored default loadout, and deop";
      },
      60_000
    );
  } finally {
    try {
      await closeGui();
    } catch {
      // best-effort GUI close
    }
    try {
      await rcon(ctx, `kill @e[tag=${DUMMY_TAG}]`);
    } catch {
      // best-effort dummy cleanup
    }
    try {
      await rcon(ctx, "setblock 10000 151 10004 minecraft:air");
    } catch {
      // best-effort block cleanup
    }
    try {
      await rcon(ctx, "forceload remove 9990 9990 10010 10010");
    } catch {
      // best-effort forceload cleanup
    }
    if (opped) {
      try {
        await rcon(ctx, `deop ${BOT}`);
      } catch {
        // harness cleanup also deops
      }
    }
  }
}
