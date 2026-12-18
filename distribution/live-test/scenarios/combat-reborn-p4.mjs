// B-134 (Phase 4): FuguCombat reborn P4 live verification.
// Covers: 16 canonical Hunter clips in /combat studio list, studio play hunter_ult_evolved & hunter_just_dodge,
// studio exit cleanup, 2-bot multiplayer proximity broadcast (<= 48m) on Paper during live Hunter combat
// (skills, dodge/heavy input, and 3-hit diamond sword combo on a training dummy).
// Player chat commands stay 11 seconds apart (command-spam-threshold-seconds=10).

export const name = "combat-reborn-p4";
export const bots = ["fugubot1", "fugubot2"];
export const budgetMs = 8 * 60 * 1000;

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const COMMAND_GAP_MS = 11_000;
const DUMMY_TAG = "fugu_combat_training_dummy";
const STUDIO_DUMMY_TAG = "fugu_combat_studio_dummy";

const CHANNEL_INPUT_C2S = "fugu:combat_input_c2s";
const CHANNEL_ACTOR_MOTION_S2C = "fugu:combat_actor_motion_s2c";
const CHANNEL_MOTION_S2C = "fugu:combat_motion_s2c";
const CHANNEL_STATE_S2C = "fugu:combat_state_s2c";
const FCA1_MAGIC = 0x46434131;
const FCI1_MAGIC = 0x46434931;

const CANONICAL_CLIPS_P4 = [
  "hunter_basic_1",
  "hunter_basic_2",
  "hunter_basic_3",
  "hunter_heavy",
  "hunter_heavy_combo",
  "hunter_dodge",
  "hunter_just_dodge",
  "hunter_rapid",
  "hunter_trap",
  "hunter_mark",
  "hunter_backstep",
  "hunter_rain",
  "hunter_net",
  "hunter_blast",
  "hunter_ult",
  "hunter_ult_evolved",
];

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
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
      `execute at ${BOT1} run data get entity @e[tag=${tag},limit=1] Health`
    )
  );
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

function decodeFca1(data) {
  if (!Buffer.isBuffer(data) || data.length < 28) return null;
  if (data.readUInt32BE(0) !== FCA1_MAGIC) return null;
  const version = data.readUInt8(4);
  const op = data.readUInt8(5);
  const uuidHex = data.subarray(6, 22).toString("hex");
  const len = data.readUInt16BE(22);
  if (24 + len + 6 > data.length) return null;
  const motionId = data.subarray(24, 24 + len).toString("utf8");
  const speed = data.readFloatBE(24 + len);
  const hitstopFrames = data.readUInt16BE(24 + len + 4);
  return { version, op, uuidHex, motionId, speed, hitstopFrames };
}

function normalizeUuidHex(uuid) {
  return String(uuid ?? "").replace(/-/g, "").toLowerCase();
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
        e.position.distanceTo(bot.entity.position) < 10
    );
    if (uuidReply.includes("[I;") && entity) {
      return { uuidReply, entity };
    }
    await ctx.sleep(200);
  }
  throw new Error("training dummy entity did not spawn");
}

async function waitStudioDummySpawned(ctx, bot, timeoutMs = 8_000) {
  const deadline = Date.now() + timeoutMs;
  let lastExists = "";
  while (Date.now() < deadline) {
    lastExists = await rcon(
      ctx,
      `execute at ${BOT1} if entity @e[tag=${STUDIO_DUMMY_TAG},distance=..10]`
    );
    const entity = Object.values(bot.entities).find(
      (e) =>
        e &&
        e !== bot.entity &&
        e.name === "armor_stand" &&
        e.position.distanceTo(bot.entity.position) < 10
    );
    if (/passed/i.test(lastExists) && entity) {
      return { existsReply: lastExists, entity };
    }
    await ctx.sleep(200);
  }
  throw new Error(`studio dummy did not spawn in front of ${BOT1}: rcon=${lastExists}`);
}

export async function run(ctx) {
  let bot1 = null;
  let bot2 = null;
  let opped1 = false;
  let inStudio = false;
  let lastCommandAt = 0;
  let placeSeq = 0;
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

  async function waitMotionReceived(motionIds, timeoutMs = 4_000) {
    const want = Array.isArray(motionIds) ? motionIds : [motionIds];
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      const found = receivedByBot2.find((pkt) => want.includes(pkt.motionId));
      if (found) return found;
      await ctx.sleep(100);
    }
    const seen = receivedByBot2.map((p) => p.motionId).join(", ") || "(none)";
    throw new Error(`bot2 did not receive FCA1 proximity broadcast for [${want.join(", ")}]; received=${seen}`);
  }

  try {
    await ctx.step(
      "join_and_setup",
      async () => {
        bot1 = await ctx.bots.join(BOT1, 90_000);
        bot2 = await ctx.bots.join(BOT2, 90_000);
        opped1 = true;
        await rcon(ctx, `op ${BOT1}`);

        for (const name of [BOT1, BOT2]) {
          await rcon(ctx, `gamemode survival ${name}`);
          await rcon(ctx, `clear ${name}`);
          await rcon(ctx, `effect clear ${name}`);
          await rcon(ctx, `effect give ${name} resistance 600 4 true`);
          await rcon(ctx, `effect give ${name} regeneration 600 2 true`);
        }

        await rcon(ctx, "forceload add 9990 9990 10010 10010");
        await rcon(ctx, "fill 9990 149 9990 10010 149 10010 minecraft:stone");
        await rcon(ctx, "fill 9990 150 9990 10010 155 10010 minecraft:air");
        await rcon(ctx, `tp ${BOT1} 10000.5 150 10000.5 0 0`);
        // Position fugubot2 exactly 8 blocks away (<= 48m proximity broadcast radius).
        await rcon(ctx, `tp ${BOT2} 10008.5 150 10000.5 90 0`);
        await ctx.sleep(400);
        await rcon(ctx, `kill @e[tag=${STUDIO_DUMMY_TAG}]`);
        await rcon(ctx, `kill @e[tag=${DUMMY_TAG}]`);
        await rcon(ctx, `execute at ${BOT1} run kill @e[type=!player,distance=..30]`);

        // Register Companion plugin channels so Paper broadcasts FCA1 proximity packets to fugubot2.
        const bot1UuidHex = normalizeUuidHex(bot1.player?.uuid);
        bot1._client.registerChannel(CHANNEL_MOTION_S2C, null, true);
        bot1._client.registerChannel(CHANNEL_ACTOR_MOTION_S2C, null, true);
        bot1._client.registerChannel(CHANNEL_STATE_S2C, null, true);
        bot2._client.registerChannel(CHANNEL_ACTOR_MOTION_S2C, null, true);
        bot2._client.on(CHANNEL_ACTOR_MOTION_S2C, (buf) => {
          const pkt = decodeFca1(buf);
          if (pkt && (!bot1UuidHex || pkt.uuidHex === bot1UuidHex)) {
            receivedByBot2.push(pkt);
          }
        });
        await ctx.sleep(300);

        const classReply = await sendCommand(
          "/class hunter",
          (text) => text.includes("戦闘ジョブ") || text.includes("ハンター")
        );
        return `${classReply} | bot2 at 8m`;
      },
      150_000
    );

    await ctx.step(
      "studio_list_16_and_play_new_clips",
      async () => {
        const enterReply = await sendCommand(
          "/combat studio enter",
          (text) => text.includes("[Studio]") && text.includes("開始")
        );
        inStudio = true;
        await waitStudioDummySpawned(ctx, bot1);

        const listReply = await sendCommand(
          "/combat studio list",
          (text) => text.includes("代表モーションID:")
        );
        const missing = CANONICAL_CLIPS_P4.filter((id) => !listReply.includes(id));
        if (missing.length > 0) {
          throw new Error(
            `/combat studio list missing ${missing.length} clips: ${missing.join(", ")}; reply=${listReply}`
          );
        }

        const playUltEvolved = await sendCommand(
          "/combat studio play hunter_ult_evolved 0.5",
          (text) => text.includes("[Studio]") && text.includes("再生: hunter_ult_evolved")
        );
        const playJustDodge = await sendCommand(
          "/combat studio play hunter_just_dodge 0.5",
          (text) => text.includes("[Studio]") && text.includes("再生: hunter_just_dodge")
        );
        await ctx.shot(bot1, "01-studio-p4-play");

        const exitReply = await sendCommand(
          "/combat studio exit",
          (text) => text.includes("[Studio]") && text.includes("終了")
        );
        inStudio = false;
        await ctx.sleep(300);

        const unlessDummyGone = await rcon(
          ctx,
          `execute at ${BOT1} unless entity @e[tag=${STUDIO_DUMMY_TAG},distance=..15]`
        );
        if (!/passed/i.test(unlessDummyGone)) {
          throw new Error(`studio dummy remained after exit: ${unlessDummyGone}`);
        }

        return `${enterReply} | 16 clips verified | ${playUltEvolved} | ${playJustDodge} | ${exitReply}`;
      },
      120_000
    );

    await ctx.step(
      "prepare_live_combat_loadout_and_dummy",
      async () => {
        await sendCommand("/combat mode combat");
        const statusReply = await sendCommand(
          "/combat status",
          (text) => text.includes("[Combat]") && text.includes("モード:")
        );
        if (!statusReply.includes("戦闘モード")) {
          throw new Error(`expected 戦闘モード, got: ${statusReply}`);
        }

        const soulReply = await sendCommand(
          "/elite souls 100",
          (text) => text.includes("ソウル") && text.includes("100")
        );
        if (!soulReply.includes("100")) {
          throw new Error(`souls setup failed: ${soulReply}`);
        }

        for (const gift of [
          "hunter_rapid 1 common nostats",
          "hunter_trap 1 common nostats",
          "hunter_backstep 1 common nostats",
          "hunter_rain 1 common nostats",
          "hunter_ult 1 common nostats",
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

        for (const [slot, skillId] of [
          [1, "hunter_rapid"],
          [2, "hunter_trap"],
          [3, "hunter_backstep"],
          [4, "hunter_rain"],
          [5, "hunter_ult"],
        ]) {
          const setReply = await sendCommand(
            `/loadout set ${slot} ${skillId}`,
            (text) => text.includes(`スロット ${slot}`) && text.includes(skillId)
          );
          if (!setReply.includes(skillId)) {
            throw new Error(`loadout set ${slot} ${skillId} failed: ${setReply}`);
          }
        }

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
        return `loadout bound + dummy spawned at ${dummy.position.x.toFixed(1)},${dummy.position.y.toFixed(1)},${dummy.position.z.toFixed(1)}`;
      },
      220_000
    );

    await ctx.step(
      "live_skills_dodge_heavy_and_3hit_combo_proximity",
      async () => {
        receivedByBot2.length = 0;
        const { entity: dummy } = await waitDummySpawned(ctx, bot1);
        await rcon(ctx, `tp ${BOT2} 10008.5 150 10000.5 90 0`);
        await bot2.lookAt(dummy.position.offset(0, 1.0, 0), true);

        // Cast 5 Hunter skills (rapid, trap, backstep, rain, ult) via /fuguskill <1-5>.
        for (const [slot, expectedMotion] of [
          [1, "hunter_rapid"],
          [2, "hunter_trap"],
          [3, "hunter_backstep"],
          [4, "hunter_rain"],
          [5, ["hunter_ult", "hunter_ult_evolved"]],
        ]) {
          await rcon(ctx, `tp ${BOT1} 10000.5 150 10000.5 0 0`);
          await equipHotbar(ctx, bot1, BOT1, "diamond_sword");
          await bot1.lookAt(dummy.position.offset(0, 1.0, 0), true);
          await ctx.sleep(150);
          await waitCommandGap();
          lastCommandAt = Date.now();
          bot1.chat(`/fuguskill ${slot}`);
          await waitMotionReceived(expectedMotion, 4_000);
        }

        // Trigger Dodge and Heavy Attack via Companion C2S input channel (FCI1).
        await rcon(ctx, `tp ${BOT1} 10000.5 150 10000.5 0 0`);
        await ctx.sleep(200);
        bot1._client.write("custom_payload", {
          channel: CHANNEL_INPUT_C2S,
          data: encodeFci1("DODGE"),
        });
        await waitMotionReceived("hunter_dodge", 4_000);
        await ctx.sleep(500);

        await rcon(ctx, `tp ${BOT1} 10000.5 150 10001.2 0 5`);
        await bot1.lookAt(dummy.position.offset(0, 1.0, 0), true);
        await ctx.sleep(150);
        bot1._client.write("custom_payload", {
          channel: CHANNEL_INPUT_C2S,
          data: encodeFci1("HEAVY"),
        });
        await waitMotionReceived(["hunter_heavy", "hunter_heavy_combo"], 4_000);
        await ctx.sleep(400);

        // Execute 3-hit diamond sword combo against training dummy within 1800ms combo window.
        await rcon(ctx, `tp ${BOT1} 10000.5 150 10001.2 0 5`);
        await equipHotbar(ctx, bot1, BOT1, "diamond_sword");
        await bot1.lookAt(dummy.position.offset(0, 1.0, 0), true);
        await ctx.sleep(150);
        for (let hit = 1; hit <= 3; hit += 1) {
          bot1._client.write("arm_animation", { hand: "main_hand" });
          bot1._client.write("attack", { entityId: dummy.id });
          await waitMotionReceived(`hunter_basic_${hit}`, 4_000);
          if (hit < 3) await ctx.sleep(450);
        }

        await ctx.sleep(400);
        const dummyHp = await entityHealth(ctx, DUMMY_TAG);
        if (dummyHp !== 1024) {
          throw new Error(`expected dummy Health=1024, got: ${dummyHp}`);
        }
        const customNameRaw = await rcon(
          ctx,
          `execute at ${BOT1} run data get entity @e[tag=${DUMMY_TAG},limit=1] CustomName`
        );
        const dpsMatch = /DPS\s+([0-9]+(?:\.[0-9]+)?)/.exec(customNameRaw);
        if (!dpsMatch || !(Number(dpsMatch[1]) > 0.0)) {
          throw new Error(`dummy DPS hologram invalid after 3-hit combo: ${customNameRaw}`);
        }

        await ctx.shot(bot2, "02-multiplayer-proximity");
        await ctx.shot(bot1, "03-combo-dummy-dps");

        const motionCounts = receivedByBot2.map((p) => p.motionId);
        return `bot2 received ${motionCounts.length} FCA1 broadcasts (${motionCounts.join(", ")}) | dummy hp=${dummyHp} dps=${dpsMatch[1]}`;
      },
      150_000
    );

    await ctx.step(
      "cleanup",
      async () => {
        if (inStudio) {
          await sendCommand("/combat studio exit");
          inStudio = false;
        }
        await rcon(ctx, `kill @e[tag=${STUDIO_DUMMY_TAG}]`);
        await rcon(ctx, `kill @e[tag=${DUMMY_TAG}]`);
        await rcon(ctx, `execute at ${BOT1} run kill @e[type=!player,distance=..30]`);
        for (const name of [BOT1, BOT2]) {
          await rcon(ctx, `clear ${name}`);
          await rcon(ctx, `effect clear ${name}`);
        }
        await sendCommand("/loadout set 1 hunter_rapid", (text) => text.includes("hunter_rapid"));
        await sendCommand("/loadout set 2 hunter_trap", (text) => text.includes("hunter_trap"));
        await sendCommand("/loadout set 3 hunter_mark", (text) => text.includes("hunter_mark") || text.includes("持っていません"));
        await sendCommand("/loadout set 4 hunter_ult", (text) => text.includes("hunter_ult"));
        await rcon(ctx, "fill 9990 149 9990 10010 155 10010 minecraft:air");
        await rcon(ctx, "forceload remove 9990 9990 10010 10010");
        await rcon(ctx, `deop ${BOT1}`);
        opped1 = false;
        return "cleaned dummies, mobs, inventories, loadout, arena, and deop";
      },
      90_000
    );
  } finally {
    try {
      await rcon(ctx, `kill @e[tag=${STUDIO_DUMMY_TAG}]`);
    } catch {
      // best-effort studio dummy cleanup
    }
    try {
      await rcon(ctx, `kill @e[tag=${DUMMY_TAG}]`);
    } catch {
      // best-effort training dummy cleanup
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
