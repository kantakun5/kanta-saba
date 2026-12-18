// B-136 (Phase 6): PoE-scale 3-Tree Radial Rune Tree, Unlock-vs-Equip Toggle,
// Soul Common MP (natural regen, basic-hit soul gain, Blood Magic at 0 souls),
// Necromancer 6-minion Legion Lord, Life Rune block reach, and independent 3-pool respec.
// Player chat commands stay 11 seconds apart (command-spam-threshold-seconds=10).

export const name = "combat-reborn-p6-runes";
export const bots = ["fugubot1", "fugubot2"];
export const budgetMs = 15 * 60 * 1000;

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const COMMAND_GAP_MS = 11_000;
const DUMMY_TAG = "fugu_combat_training_dummy";
const MINION_TAG = "fugu_combat_minion";
const HUSK_TAG = "fugu_p6_soul_husk";

const CHANNEL_INPUT_C2S = "fugu:combat_input_c2s";
const CHANNEL_ACTOR_MOTION_S2C = "fugu:combat_actor_motion_s2c";
const CHANNEL_MOTION_S2C = "fugu:combat_motion_s2c";
const CHANNEL_STATE_S2C = "fugu:combat_state_s2c";
const CHANNEL_TREE_S2C = "fugu:combat_tree_s2c";
const CHANNEL_TREE_C2S = "fugu:combat_tree_c2s";

const FCT1_MAGIC = 0x46435431;
const FCR1_MAGIC = 0x46435231;
const FCI1_MAGIC = 0x46434931;
const FCA1_MAGIC = 0x46434131;

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

function lastNumber(text) {
  const nums = String(text ?? "").match(/-?\d+(?:\.\d+)?/g);
  if (!nums) return NaN;
  return Number(nums[nums.length - 1]);
}

async function rcon(ctx, command) {
  return strip(await ctx.rcon.command(command));
}

async function attrValue(ctx, attrName, target = BOT1) {
  const raw = await rcon(ctx, `attribute ${target} ${attrName} get`);
  const val = lastNumber(raw);
  if (Number.isNaN(val)) {
    throw new Error(`attribute ${attrName} get not numeric for ${target}: ${raw}`);
  }
  return val;
}

async function playerHealth(ctx, playerName) {
  const raw = await rcon(ctx, `data get entity ${playerName} Health`);
  const val = lastNumber(raw);
  if (Number.isNaN(val)) {
    throw new Error(`Health not numeric for ${playerName}: ${raw}`);
  }
  return val;
}

function encodeFci1(action) {
  const actionBytes = Buffer.from(String(action), "utf8");
  const buf = Buffer.alloc(8 + actionBytes.length);
  buf.writeUInt32BE(FCI1_MAGIC, 0);
  buf.writeUInt16BE(1, 4);
  buf.writeUInt16BE(actionBytes.length, 6);
  actionBytes.copy(buf, 8);
  return buf;
}

function encodeFcr1(action) {
  const actionBytes = Buffer.from(String(action), "utf8");
  const buf = Buffer.alloc(8 + actionBytes.length);
  buf.writeUInt32BE(FCR1_MAGIC, 0);
  buf.writeUInt16BE(1, 4);
  buf.writeUInt16BE(actionBytes.length, 6);
  actionBytes.copy(buf, 8);
  return buf;
}

function decodeFct1(data) {
  if (!Buffer.isBuffer(data) || data.length < 10) return null;
  if (data.readUInt32BE(0) !== FCT1_MAGIC) return null;
  const version = data.readUInt16BE(4);
  if (version !== 1) return null;
  const len = data.readInt32BE(6);
  if (len <= 0 || 10 + len !== data.length) return null;
  return JSON.parse(data.subarray(10, 10 + len).toString("utf8"));
}

function decodeFca1(data) {
  if (!Buffer.isBuffer(data) || data.length < 28) return null;
  if (data.readUInt32BE(0) !== FCA1_MAGIC) return null;
  const version = data.readUInt8(4);
  const op = data.readUInt8(5);
  const uuidHex = data.subarray(6, 22).toString("hex");
  const len = data.readUInt16BE(22);
  if (24 + len + 6 > data.length) return null;
  const motionId = data.subarray(24, 24 + len).toString("utf8");
  return { version, op, uuidHex, motionId };
}

function normalizeUuidHex(uuid) {
  return String(uuid ?? "").replace(/-/g, "").toLowerCase();
}

function parseSoulsFromStatus(statusReply) {
  const m = /ソウル:\s*(\d+)\/(\d+)/.exec(String(statusReply ?? ""));
  return m ? Number(m[1]) : NaN;
}

function parseEntityCount(reply) {
  if (!/passed/i.test(String(reply ?? ""))) return 0;
  const m = /count:\s*(\d+)/i.exec(String(reply ?? ""));
  return m ? Number(m[1]) : 1;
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
    const found = bot.inventory.items().find((item) => item && item.name === itemName);
    if (found) return found;
    await ctx.sleep(150);
  }
  const names = bot.inventory.items().map((i) => `${i.name}@${i.slot}`).join(",");
  throw new Error(`item ${itemName} missing in inventory (${names || "empty"})`);
}

async function equipHotbar(ctx, bot, botName, itemName) {
  const item = await waitInventoryItem(ctx, bot, itemName);
  if (item.slot < 36 || item.slot > 44) {
    throw new Error(`item ${itemName} not in hotbar (slot=${item.slot})`);
  }
  bot.setQuickBarSlot(item.slot - 36);
  const deadline = Date.now() + 3_000;
  while (Date.now() < deadline) {
    const held = await rcon(ctx, `data get entity ${botName} SelectedItem.id`);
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
      `execute at ${BOT1} run data get entity @e[tag=${DUMMY_TAG},limit=1] UUID`
    );
    const entity = Object.values(bot.entities).find(
      (e) =>
        e &&
        e !== bot.entity &&
        e.name === "armor_stand" &&
        e.position.distanceTo(bot.entity.position) < 12
    );
    if (uuidReply.includes("[I;") && entity) {
      return { uuidReply, entity };
    }
    await ctx.sleep(200);
  }
  throw new Error("training dummy entity did not spawn");
}

function computeShortestUnlockPath(snap, targetId) {
  const nodes = Array.isArray(snap?.nodes) ? snap.nodes : [];
  const byId = new Map();
  const children = new Map();
  for (const n of nodes) {
    byId.set(n.id, n);
  }
  const target = byId.get(targetId);
  if (!target) {
    throw new Error(`target rune ${targetId} missing in view ${snap?.view}`);
  }
  if (target.unlocked) return [];
  for (const n of nodes) {
    for (const req of n.req || []) {
      if (!children.has(req)) children.set(req, []);
      children.get(req).push(n.id);
    }
  }
  const queue = [];
  const parent = new Map();
  const visited = new Set();
  for (const n of nodes) {
    if (n.unlocked) {
      queue.push(n.id);
      visited.add(n.id);
    }
  }
  let found = false;
  while (queue.length > 0 && !found) {
    const cur = queue.shift();
    for (const nxt of children.get(cur) || []) {
      if (!visited.has(nxt)) {
        visited.add(nxt);
        parent.set(nxt, cur);
        if (nxt === targetId) {
          found = true;
          break;
        }
        queue.push(nxt);
      }
    }
  }
  if (!found) {
    throw new Error(`no prerequisite path from unlocked nodes to ${targetId} in view=${snap?.view}`);
  }
  const path = [];
  let cur = targetId;
  while (cur) {
    const node = byId.get(cur);
    if (node && !node.unlocked) path.push(cur);
    cur = parent.get(cur);
  }
  path.reverse();
  return path;
}

export async function run(ctx) {
  let bot1 = null;
  let bot2 = null;
  let opped1 = false;
  let lastCommandAt = 0;
  let lastCombatAt = 0;
  let placeSeq = 0;
  let latestTreeSnap = null;
  let treeSeq = 0;
  const receivedByBot2 = [];

  async function waitCommandGap() {
    const wait = lastCommandAt + COMMAND_GAP_MS - Date.now();
    if (wait > 0) await ctx.sleep(wait);
  }

  async function sendCommand(command, predicate = null, timeoutMs = 15_000) {
    await waitCommandGap();
    lastCommandAt = Date.now();
    if (!predicate) {
      bot1.chat(command);
      await ctx.sleep(600);
      return "";
    }
    const seen = [];
    const onMsg = (message) => seen.push(strip(message));
    bot1.on("messagestr", onMsg);
    const heard = ctx.bots.waitMessage(bot1, (line) => predicate(strip(line)), timeoutMs);
    bot1.chat(command);
    try {
      return strip(await heard);
    } catch (err) {
      throw new Error(`${command}: ${err.message}; saw=${seen.join(" | ") || "(none)"}`);
    } finally {
      bot1.removeListener("messagestr", onMsg);
    }
  }

  async function sendTreeAction(action, predicate, timeoutMs = 6_000) {
    const startSeq = treeSeq;
    bot1._client.write("custom_payload", {
      channel: CHANNEL_TREE_C2S,
      data: encodeFcr1(action),
    });
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      if (treeSeq > startSeq && latestTreeSnap && (!predicate || predicate(latestTreeSnap))) {
        return latestTreeSnap;
      }
      await ctx.sleep(80);
    }
    throw new Error(
      `tree action ${action} timed out (view=${latestTreeSnap?.view}, notice=${latestTreeSnap?.notice})`
    );
  }

  async function waitOutOfCombat(timeoutMs = 13_000) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      latestTreeSnap = await sendTreeAction("REFRESH");
      if (latestTreeSnap && !latestTreeSnap.inCombat) {
        return latestTreeSnap;
      }
      await ctx.sleep(700);
    }
    throw new Error(
      `timed out waiting for !inCombat (inCombat=${latestTreeSnap?.inCombat}, notice=${latestTreeSnap?.notice})`
    );
  }

  async function switchTreeView(view) {
    return sendTreeAction(
      `VIEW:${view}`,
      (s) => String(s.view).toLowerCase() === view.toLowerCase()
    );
  }

  async function unlockPathTo(targetId) {
    if (!latestTreeSnap) {
      throw new Error("no tree snapshot before unlockPathTo");
    }
    const path = computeShortestUnlockPath(latestTreeSnap, targetId);
    for (const id of path) {
      const snap = await sendTreeAction(`UNLOCK:${id}`, (s) => {
        const n = (s.nodes || []).find((item) => item.id === id);
        return Boolean(n && n.unlocked);
      });
      latestTreeSnap = snap;
    }
    const target = (latestTreeSnap.nodes || []).find((n) => n.id === targetId);
    if (!target || !target.unlocked || !target.equipped) {
      throw new Error(`unlockPathTo(${targetId}) failed: unlocked=${target?.unlocked} equipped=${target?.equipped}`);
    }
    return latestTreeSnap;
  }

  async function waitMotionReceived(sinceIdx, timeoutMs = 4_000) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      if (receivedByBot2.length > sinceIdx) {
        return receivedByBot2[receivedByBot2.length - 1];
      }
      await ctx.sleep(100);
    }
    throw new Error("bot2 did not receive FCA1 broadcast for cast");
  }

  async function switchJob(jobId, expectedDisplay) {
    return sendCommand(
      `/class ${jobId}`,
      (text) => text.includes("戦闘ジョブ") && text.includes(expectedDisplay)
    );
  }

  try {
    await ctx.step(
      "join_setup_and_dummy",
      async () => {
        bot1 = await ctx.bots.join(BOT1, 90_000);
        bot2 = await ctx.bots.join(BOT2, 90_000);
        opped1 = true;
        await rcon(ctx, `op ${BOT1}`);
        await rcon(ctx, "time set noon");
        await rcon(ctx, "weather clear");

        for (const playerName of [BOT1, BOT2]) {
          await rcon(ctx, `gamemode survival ${playerName}`);
          await rcon(ctx, `clear ${playerName}`);
          await rcon(ctx, `effect clear ${playerName}`);
          await rcon(ctx, `effect give ${playerName} resistance 600 4 true`);
          await rcon(ctx, `effect give ${playerName} regeneration 600 2 true`);
        }

        await rcon(ctx, "forceload add 9990 9990 10010 10010");
        await rcon(ctx, "fill 9990 149 9990 10010 149 10010 minecraft:stone");
        await rcon(ctx, "fill 9990 150 9990 10010 155 10010 minecraft:air");
        await rcon(ctx, `tp ${BOT1} 10000.5 150 10000.5 0 0`);
        await rcon(ctx, `tp ${BOT2} 10004.5 150 10000.5 90 0`);
        await ctx.sleep(400);
        await rcon(ctx, `kill @e[tag=${DUMMY_TAG}]`);
        await rcon(ctx, `kill @e[tag=${MINION_TAG}]`);
        await rcon(ctx, `kill @e[tag=${HUSK_TAG}]`);
        await rcon(ctx, `execute at ${BOT1} run kill @e[type=!player,distance=..30]`);

        const bot1UuidHex = normalizeUuidHex(bot1.player?.uuid);
        bot1._client.registerChannel(CHANNEL_MOTION_S2C, null, true);
        bot1._client.registerChannel(CHANNEL_ACTOR_MOTION_S2C, null, true);
        bot1._client.registerChannel(CHANNEL_STATE_S2C, null, true);
        bot1._client.registerChannel(CHANNEL_TREE_S2C, null, true);
        bot1._client.registerChannel(CHANNEL_TREE_C2S, null, true);
        bot1._client.registerChannel(CHANNEL_INPUT_C2S, null, true);
        bot1._client.on(CHANNEL_TREE_S2C, (buf) => {
          const snap = decodeFct1(buf);
          if (snap) {
            latestTreeSnap = snap;
            treeSeq += 1;
          }
        });

        bot2._client.registerChannel(CHANNEL_ACTOR_MOTION_S2C, null, true);
        bot2._client.on(CHANNEL_ACTOR_MOTION_S2C, (buf) => {
          const pkt = decodeFca1(buf);
          if (pkt && (!bot1UuidHex || pkt.uuidHex === bot1UuidHex)) {
            receivedByBot2.push(pkt);
          }
        });
        await ctx.sleep(300);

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
          if (bot1.inventory.items().some((item) => item && item.name === "armor_stand")) {
            dummyGranted = true;
            break;
          }
          const dummyReply = await rcon(ctx, `combat admin dummy ${BOT1}`);
          ctx.note(`admin dummy -> ${dummyReply}`);
          // grantAdminDummyIfWithinLimit is async: the sync RCON reply is "" while
          // the ownership count -> main-thread grant is in flight, so only an
          // explicit refusal is an error; await the item arrival itself.
          if (/できません|失敗|見つかりません|上限|OPのみ/.test(dummyReply)) {
            throw new Error(`admin dummy grant failed: ${dummyReply}`);
          }
          try {
            await waitInventoryItem(ctx, bot1, "armor_stand", 2_000);
            dummyGranted = true;
          } catch {
            // Scan still in flight (fail-closed, no item): retry the grant.
          }
        }
        if (!dummyGranted) {
          throw new Error("item armor_stand missing in inventory after 45s of combat admin dummy retries");
        }
        await equipHotbar(ctx, bot1, BOT1, "armor_stand");
        const block = await waitBlock(ctx, bot1, 10000, 149, 10003, "stone");
        await bot1.lookAt(block.position.offset(0.5, 1.0, 0.5), true);
        await ctx.sleep(200);
        placeSeq += 1;
        bot1._client.write("block_place", {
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
        const { entity: dummy } = await waitDummySpawned(ctx, bot1);
        await rcon(ctx, `give ${BOT1} minecraft:diamond_sword`);
        await equipHotbar(ctx, bot1, BOT1, "diamond_sword");
        return `arena + dummy ready at ${dummy.position.x.toFixed(1)},${dummy.position.y.toFixed(1)},${dummy.position.z.toFixed(1)}`;
      },
      150_000
    );

    await ctx.step(
      "three_pool_sp_and_unlock_vs_equip_toggle",
      async () => {
        await switchJob("hunter", "ハンター");
        await sendCommand("/combat mode life");
        await sendCommand("/combat runexp combat 120000");
        await sendCommand("/combat runexp life 120000");
        await sendCommand("/combat runexp job 120000");

        // Open radial rune tree via /runes and verify 85-node combat snapshot + 3-pool SP totals.
        await sendCommand("/runes");
        const openDeadline = Date.now() + 6_000;
        while (Date.now() < openDeadline && (!latestTreeSnap || latestTreeSnap.view !== "combat")) {
          await ctx.sleep(100);
        }
        if (!latestTreeSnap || latestTreeSnap.view !== "combat" || (latestTreeSnap.nodes || []).length < 80) {
          latestTreeSnap = await sendTreeAction("OPEN:combat", (s) => s.view === "combat" && (s.nodes || []).length >= 80);
        }
        if (!(latestTreeSnap.combatSpTotal > 0 && latestTreeSnap.lifeSpTotal > 0 && latestTreeSnap.jobSpTotal > 0)) {
          throw new Error(
            `expected positive 3-pool SP totals: combat=${latestTreeSnap.combatSpTotal} life=${latestTreeSnap.lifeSpTotal} job=${latestTreeSnap.jobSpTotal}`
          );
        }

        // Ensure clean pool before measuring ks_glass_cannon HP drawback
        await waitOutOfCombat();
        latestTreeSnap = await sendTreeAction("RESPEC:combat", (s) => s.combatSp === s.combatSpTotal);
        const baseMaxHp = await attrValue(ctx, "minecraft:max_health");

        await unlockPathTo("ks_glass_cannon");
        const glassHp = await attrValue(ctx, "minecraft:max_health");
        if (!(glassHp < baseMaxHp - 1.0)) {
          throw new Error(`ks_glass_cannon did not lower max_health: base=${baseMaxHp} equipped=${glassHp}`);
        }

        // Toggle OFF without respec -> unlocked remains true, equipped becomes false, max_health restores!
        latestTreeSnap = await sendTreeAction("TOGGLE:ks_glass_cannon", (s) => {
          const n = (s.nodes || []).find((it) => it.id === "ks_glass_cannon");
          return Boolean(n && n.unlocked && !n.equipped);
        });
        const restoredHp = await attrValue(ctx, "minecraft:max_health");
        if (Math.abs(restoredHp - baseMaxHp) > 0.5) {
          throw new Error(`TOGGLE OFF ks_glass_cannon did not restore max_health: base=${baseMaxHp} restored=${restoredHp}`);
        }
        return `3-pool SP=${latestTreeSnap.combatSpTotal}/${latestTreeSnap.lifeSpTotal}/${latestTreeSnap.jobSpTotal}; glass_cannon HP ${baseMaxHp}->${glassHp}->${restoredHp}`;
      },
      210_000
    );

    await ctx.step(
      "soul_regen_hit_gain_and_blood_magic",
      async () => {
        // 1) Test natural soul regen BEFORE unlocking ks_blood_magic (-100% regen).
        await sendCommand("/combat mode combat");
        await sendCommand("/elite souls 15", (t) => t.includes("ソウル") && t.includes("15"));
        const status1 = await sendCommand("/combat status", (t) => t.includes("[Combat]") && t.includes("ソウル:"));
        const soulsBeforeRegen = parseSoulsFromStatus(status1);
        await ctx.sleep(3_500);
        const status2 = await sendCommand("/combat status", (t) => t.includes("[Combat]") && t.includes("ソウル:"));
        const soulsAfterRegen = parseSoulsFromStatus(status2);
        if (!(soulsAfterRegen > soulsBeforeRegen)) {
          throw new Error(`soul natural regen did not increase souls: ${soulsBeforeRegen}->${soulsAfterRegen}`);
        }

        // 2) Unlock ks_soul_tyrant, then ks_blood_magic (shares soul_doctrine exclusiveGroup and auto-unequips tyrant).
        await sendCommand("/combat mode life");
        await switchTreeView("combat");
        await unlockPathTo("ks_soul_tyrant");
        await unlockPathTo("ks_blood_magic");
        const bloodNode = (latestTreeSnap.nodes || []).find((n) => n.id === "ks_blood_magic");
        if (!bloodNode || !bloodNode.equipped) {
          throw new Error(`ks_blood_magic not equipped after unlock: ${JSON.stringify(bloodNode)}`);
        }

        // Explicitly bind a soul-cost Hunter skill (hunter_rain, 20 souls) into slot 0 (1-based /loadout set 1).
        await sendCommand("/elite give hunter_rain 1 common");
        await sendCommand("/combat migrate");
        await sendCommand("/loadout set 1 hunter_rain", (t) => t.includes("スロット 1") && t.includes("hunter_rain"));

        // 3) Test basic-hit soul gain WHILE ks_blood_magic is equipped (0/s natural regen -> zero false positive!).
        await sendCommand("/combat mode combat");
        await rcon(
          ctx,
          `summon minecraft:husk 10000.5 150 10002.2 {NoAI:1b,Silent:1b,Tags:["${HUSK_TAG}"],Health:100f,Attributes:[{Name:"minecraft:max_health",Base:100.0}]}`
        );
        await ctx.sleep(300);
        await sendCommand("/elite souls 10", (t) => t.includes("ソウル") && t.includes("10"));
        const statusPreHit = await sendCommand("/combat status", (t) => t.includes("[Combat]") && t.includes("ソウル:"));
        const soulsBeforeHit = parseSoulsFromStatus(statusPreHit);

        await rcon(ctx, `tp ${BOT1} 10000.5 150 10000.5 0 0`);
        const huskEntity = Object.values(bot1.entities).find(
          (e) => e && e.name === "husk" && e.position.distanceTo(bot1.entity.position) < 6
        );
        if (!huskEntity) {
          throw new Error("spawned soul-hit husk not visible to bot1");
        }
        await bot1.lookAt(huskEntity.position.offset(0, 1.0, 0), true);
        await ctx.sleep(150);
        bot1.attack(huskEntity);
        await ctx.sleep(600);
        const huskHpAfter = await playerHealth(ctx, `@e[tag=${HUSK_TAG},limit=1]`).catch(async () => {
          const raw = await rcon(ctx, `data get entity @e[tag=${HUSK_TAG},limit=1] Health`);
          return lastNumber(raw);
        });
        if (!(huskHpAfter > 0)) {
          throw new Error(`husk died unexpectedly on basic hit (hp=${huskHpAfter})`);
        }
        const statusPostHit = await sendCommand("/combat status", (t) => t.includes("[Combat]") && t.includes("ソウル:"));
        const soulsAfterHit = parseSoulsFromStatus(statusPostHit);
        if (!(soulsAfterHit > soulsBeforeHit)) {
          throw new Error(`basic hit on mob did not gain souls: ${soulsBeforeHit}->${soulsAfterHit}`);
        }
        await rcon(ctx, `kill @e[tag=${HUSK_TAG}]`);

        // 4) Test ks_blood_magic: casting SKILL:0 (hunter_rain) at 0 souls spends HP safely instead of failing!
        await rcon(ctx, `effect clear ${BOT1}`);
        await rcon(ctx, `effect give ${BOT1} instant_health 1 5 true`);
        await ctx.sleep(300);
        await sendCommand("/elite souls 0", (t) => t.includes("ソウル") && t.includes("0"));
        const hpBeforeBlood = await playerHealth(ctx, BOT1);
        const { entity: dummy } = await waitDummySpawned(ctx, bot1);
        await bot1.lookAt(dummy.position.offset(0, 1.0, 0), true);
        await ctx.sleep(150);
        const fcaBefore = receivedByBot2.length;
        bot1._client.write("custom_payload", {
          channel: CHANNEL_INPUT_C2S,
          data: encodeFci1("SKILL:0"),
        });
        const pkt = await waitMotionReceived(fcaBefore, 5_000);
        await ctx.sleep(400);
        const hpAfterBlood = await playerHealth(ctx, BOT1);
        if (!(hpAfterBlood < hpBeforeBlood) || hpAfterBlood < 1.0) {
          throw new Error(
            `ks_blood_magic at 0 souls did not spend HP safely: before=${hpBeforeBlood} after=${hpAfterBlood} motion=${pkt.motionId}`
          );
        }
        await rcon(ctx, `effect give ${BOT1} resistance 600 4 true`);
        await rcon(ctx, `effect give ${BOT1} regeneration 600 2 true`);
        return `regen ${soulsBeforeRegen}->${soulsAfterRegen}; hit ${soulsBeforeHit}->${soulsAfterHit}; blood_magic HP ${hpBeforeBlood.toFixed(1)}->${hpAfterBlood.toFixed(1)} (${pkt.motionId})`;
      },
      260_000
    );

    await ctx.step(
      "necromancer_legion_lord_6_minions",
      async () => {
        await sendCommand("/combat mode life");
        await switchJob("necromancer", "ネクロマンサー");
        await sendCommand("/combat runexp job 120000");
        await rcon(ctx, `give ${BOT1} minecraft:netherite_hoe`);
        await equipHotbar(ctx, bot1, BOT1, "netherite_hoe");

        await switchTreeView("necromancer");
        if (latestTreeSnap.jobSp < latestTreeSnap.jobSpTotal) {
          latestTreeSnap = await sendTreeAction("RESPEC:job:necromancer", (s) => s.jobSp === s.jobSpTotal);
        }
        await unlockPathTo("necromancer_ks_legion_lord");
        await unlockPathTo("necromancer_ks_bone_sovereign");

        await sendCommand("/elite give necromancer_summon 1 common");
        await sendCommand("/combat migrate");
        await sendCommand("/loadout set 1 necromancer_summon", (t) => t.includes("スロット 1") && t.includes("necromancer_summon"));

        await sendCommand("/combat mode combat");
        await sendCommand("/elite souls 100", (t) => t.includes("ソウル") && t.includes("100"));
        const { entity: dummy } = await waitDummySpawned(ctx, bot1);
        await bot1.lookAt(dummy.position.offset(0, 1.0, 0), true);
        await ctx.sleep(200);

        let minionCount = 0;
        const summonDeadline = Date.now() + 22_000;
        while (Date.now() < summonDeadline) {
          bot1._client.write("custom_payload", {
            channel: CHANNEL_INPUT_C2S,
            data: encodeFci1("SKILL:0"),
          });
          lastCombatAt = Date.now();
          await ctx.sleep(400);
          const countReply = await rcon(
            ctx,
            `execute at ${BOT1} if entity @e[tag=${MINION_TAG},distance=..30]`
          );
          minionCount = parseEntityCount(countReply);
          if (minionCount >= 6) {
            break;
          }
        }
        if (minionCount <= 4) {
          throw new Error(`necromancer_ks_legion_lord expected >4 minions (up to 6), got ${minionCount}`);
        }

        await sendCommand("/combat mode life");
        const despawnDeadline = Date.now() + 5_000;
        let despawned = false;
        while (Date.now() < despawnDeadline) {
          const check = await rcon(ctx, `execute unless entity @e[tag=${MINION_TAG}]`);
          if (/passed/i.test(check)) {
            despawned = true;
            break;
          }
          await ctx.sleep(300);
        }
        if (!despawned) {
          throw new Error("not all 6 minions despawned cleanly in LIFE mode");
        }
        return `spawned ${minionCount} minions (>4 cap) and despawned all in LIFE mode`;
      },
      180_000
    );

    await ctx.step(
      "life_rune_sky_architect_block_reach",
      async () => {
        await sendCommand("/combat mode life");
        latestTreeSnap = await sendTreeAction("RESPEC:life", (s) => s.lifeSp === s.lifeSpTotal);
        const reachBefore = await attrValue(ctx, "minecraft:block_interaction_range");
        await switchTreeView("life");
        await unlockPathTo("ks_sky_architect");
        const reachAfter = await attrValue(ctx, "minecraft:block_interaction_range");
        if (!(reachAfter > reachBefore + 2.0)) {
          throw new Error(`ks_sky_architect did not raise block_interaction_range: ${reachBefore}->${reachAfter}`);
        }
        return `block_interaction_range ${reachBefore.toFixed(2)}->${reachAfter.toFixed(2)}`;
      },
      120_000
    );

    await ctx.step(
      "independent_pool_respec_and_cleanup",
      async () => {
        // Wait for the 8-second inCombat window to expire cleanly before respec.
        await rcon(ctx, `execute at ${BOT1} run kill @e[type=!player,tag=!${DUMMY_TAG},distance=..48]`);
        const calmWaitMs = lastCombatAt + 9_500 - Date.now();
        if (calmWaitMs > 0) {
          await ctx.sleep(calmWaitMs);
        }
        await waitOutOfCombat();
        // Verify each pool respecs independently without touching the other two pools.
        const afterCombatRespec = await sendTreeAction(
          "RESPEC:combat",
          (s) => s.combatSp === s.combatSpTotal
        );
        if (!(afterCombatRespec.lifeSp < afterCombatRespec.lifeSpTotal && afterCombatRespec.jobSp < afterCombatRespec.jobSpTotal)) {
          throw new Error(
            `RESPEC:combat touched other pools: life=${afterCombatRespec.lifeSp}/${afterCombatRespec.lifeSpTotal} job=${afterCombatRespec.jobSp}/${afterCombatRespec.jobSpTotal}`
          );
        }

        await ctx.sleep(150);
        await waitOutOfCombat();
        const afterLifeRespec = await sendTreeAction(
          "RESPEC:life",
          (s) => s.lifeSp === s.lifeSpTotal
        );
        if (!(afterLifeRespec.jobSp < afterLifeRespec.jobSpTotal)) {
          throw new Error(
            `RESPEC:life touched job pool: job=${afterLifeRespec.jobSp}/${afterLifeRespec.jobSpTotal}`
          );
        }

        await ctx.sleep(150);
        await waitOutOfCombat();
        const afterJobRespec = await sendTreeAction(
          "RESPEC:job:necromancer",
          (s) => s.jobSp === s.jobSpTotal
        );
        if (afterJobRespec.combatSp !== afterJobRespec.combatSpTotal || afterJobRespec.lifeSp !== afterJobRespec.lifeSpTotal) {
          throw new Error("unexpected pool mismatch after RESPEC:job:necromancer");
        }

        await rcon(ctx, `kill @e[tag=${MINION_TAG}]`);
        await rcon(ctx, `kill @e[tag=${DUMMY_TAG}]`);
        await rcon(ctx, `kill @e[tag=${HUSK_TAG}]`);
        await rcon(ctx, `execute at ${BOT1} run kill @e[type=!player,distance=..30]`);
        for (const playerName of [BOT1, BOT2]) {
          await rcon(ctx, `clear ${playerName}`);
          await rcon(ctx, `effect clear ${playerName}`);
        }
        await switchJob("hunter", "ハンター");
        await rcon(ctx, "fill 9990 149 9990 10010 155 10010 minecraft:air");
        await rcon(ctx, "forceload remove 9990 9990 10010 10010");
        await rcon(ctx, `deop ${BOT1}`);
        opped1 = false;
        return "independent 3-pool respec verified + full cleanup";
      },
      120_000
    );
  } finally {
    try {
      await rcon(ctx, `kill @e[tag=${MINION_TAG}]`);
    } catch {
      // best-effort minion cleanup
    }
    try {
      await rcon(ctx, `kill @e[tag=${HUSK_TAG}]`);
    } catch {
      // best-effort husk cleanup
    }
    try {
      await rcon(ctx, `kill @e[tag=${DUMMY_TAG}]`);
    } catch {
      // best-effort dummy cleanup
    }
    try {
      await rcon(ctx, "fill 9990 149 9990 10010 155 10010 minecraft:air");
    } catch {
      // best-effort arena cleanup
    }
    try {
      await rcon(ctx, "forceload remove 9990 9990 10010 10010");
    } catch {
      // best-effort forceload cleanup
    }
    if (opped1) {
      try {
        await rcon(ctx, `deop ${BOT1}`);
      } catch {
        // harness cleanup also deops
      }
    }
  }
}
