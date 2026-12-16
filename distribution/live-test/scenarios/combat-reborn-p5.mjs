// B-135 (Phase 5): FuguCombat reborn 6-Job live verification.
// Covers: job switching & per-job loadout persistence across all 6 jobs,
// Warrior cleave/guard/ult + FCA1, Mage fireball/frost_nova/sanctuary/ult elemental reaction,
// Assassin shadow_step/venom/detonate/ult, Priest party heal/aegis/ult + soul gain,
// Necromancer safe minion lifecycle (fugu_combat_minion spawn, non-aggro on players, LIFE mode despawn),
// and zero FuguCombat server log errors.
// Player chat commands stay 11 seconds apart (command-spam-threshold-seconds=10).

export const name = "combat-reborn-p5";
export const bots = ["fugubot1", "fugubot2"];
export const budgetMs = 15 * 60 * 1000;

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const COMMAND_GAP_MS = 11_000;
const DUMMY_TAG = "fugu_combat_training_dummy";
const STUDIO_DUMMY_TAG = "fugu_combat_studio_dummy";
const MINION_TAG = "fugu_combat_minion";

const CHANNEL_INPUT_C2S = "fugu:combat_input_c2s";
const CHANNEL_ACTOR_MOTION_S2C = "fugu:combat_actor_motion_s2c";
const CHANNEL_MOTION_S2C = "fugu:combat_motion_s2c";
const CHANNEL_STATE_S2C = "fugu:combat_state_s2c";
const FCA1_MAGIC = 0x46434131;
const FCI1_MAGIC = 0x46434931;

const JOB_LABELS = [
  ["warrior", "ウォーリアー"],
  ["mage", "メイジ"],
  ["assassin", "アサシン"],
  ["priest", "プリースト"],
  ["necromancer", "ネクロマンサー"],
  ["hunter", "ハンター"],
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

async function playerHealth(ctx, playerName) {
  return number(await rcon(ctx, `data get entity ${playerName} Health`));
}

async function playerAbsorption(ctx, playerName) {
  return number(await rcon(ctx, `data get entity ${playerName} AbsorptionAmount`));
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

function parseSoulsFromStatus(statusReply) {
  const m = /ソウル:\s*(\d+)\/(\d+)/.exec(String(statusReply ?? ""));
  return m ? Number(m[1]) : NaN;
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
        e.position.distanceTo(bot.entity.position) < 12
    );
    if (uuidReply.includes("[I;") && entity) {
      return { uuidReply, entity };
    }
    await ctx.sleep(200);
  }
  throw new Error("training dummy entity did not spawn");
}

async function waitDummyDpsPositive(ctx, label, timeoutMs = 3_000) {
  const deadline = Date.now() + timeoutMs;
  let lastName = "";
  while (Date.now() < deadline) {
    lastName = await rcon(
      ctx,
      `execute at ${BOT1} run data get entity @e[tag=${DUMMY_TAG},limit=1] CustomName`
    );
    const m = /DPS\s+([0-9]+(?:\.[0-9]+)?)/.exec(lastName);
    if (m && Number(m[1]) > 0) {
      return Number(m[1]);
    }
    await ctx.sleep(150);
  }
  throw new Error(`${label}: dummy DPS did not become positive; CustomName=${lastName}`);
}

export async function run(ctx) {
  let bot1 = null;
  let bot2 = null;
  let opped1 = false;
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
    throw new Error(
      `bot2 did not receive FCA1 proximity broadcast for [${want.join(", ")}]; received=${seen}`
    );
  }

  async function castSlot(slot, expectedMotions, dummy) {
    await rcon(ctx, `tp ${BOT1} 10000.5 150 10000.5 0 0`);
    await bot1.lookAt(dummy.position.offset(0, 1.0, 0), true);
    await ctx.sleep(150);
    await waitCommandGap();
    lastCommandAt = Date.now();
    bot1.chat(`/fuguskill ${slot}`);
    return waitMotionReceived(expectedMotions, 5_000);
  }

  // Sends FCI1 plugin message (not chat) so combo follow-ups stay within the 6s aura/venom TTL without hitting command-spam-threshold-seconds=10.
  async function castSlotFci1(slot, expectedMotions, dummy, delayMs = 500) {
    await rcon(ctx, `tp ${BOT1} 10000.5 150 10000.5 0 0`);
    await bot1.lookAt(dummy.position.offset(0, 1.0, 0), true);
    await ctx.sleep(delayMs);
    bot1._client.write("custom_payload", {
      channel: CHANNEL_INPUT_C2S,
      data: encodeFci1(`SKILL:${slot - 1}`),
    });
    return waitMotionReceived(expectedMotions, 5_000);
  }

  async function switchJob(jobId, expectedDisplay) {
    const reply = await sendCommand(
      `/class ${jobId}`,
      (text) => text.includes("戦闘ジョブ") && text.includes(expectedDisplay)
    );
    return reply;
  }

  try {
    await ctx.step(
      "join_setup_and_dummy",
      async () => {
        bot1 = await ctx.bots.join(BOT1, 90_000);
        bot2 = await ctx.bots.join(BOT2, 90_000);
        opped1 = true;
        await rcon(ctx, `op ${BOT1}`);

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
        await rcon(ctx, `kill @e[tag=${STUDIO_DUMMY_TAG}]`);
        await rcon(ctx, `kill @e[tag=${DUMMY_TAG}]`);
        await rcon(ctx, `kill @e[tag=${MINION_TAG}]`);
        await rcon(ctx, `execute at ${BOT1} run kill @e[type=!player,distance=..30]`);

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
      "job_switching_and_loadout_persistence",
      async () => {
        // Bind a distinct Hunter skill to slot 5 so we can verify per-job loadout persistence after cycling 5 jobs.
        await switchJob("hunter", "ハンター");
        await sendCommand("/combat mode combat");
        const giveRapid = await sendCommand(
          "/elite give hunter_rapid 1 common nostats",
          (text) => text.includes("付与") || text.includes("失敗") || text.includes("未知")
        );
        if (!giveRapid.includes("付与")) throw new Error(`elite give hunter_rapid failed: ${giveRapid}`);
        const migrate = await sendCommand("/combat migrate", (text) => text.includes("取り込"));
        if (!migrate.includes("取り込")) throw new Error(`migrate failed: ${migrate}`);
        const bindSlot5 = await sendCommand(
          "/loadout set 5 hunter_rapid",
          (text) => text.includes("スロット 5") && text.includes("hunter_rapid")
        );
        if (!bindSlot5.includes("hunter_rapid")) throw new Error(`loadout set 5 failed: ${bindSlot5}`);

        const replies = [];
        for (const [jobId, display] of JOB_LABELS) {
          const r = await switchJob(jobId, display);
          replies.push(`${jobId}:${r}`);
        }

        // Verify Hunter slot 5 persisted across warrior -> mage -> assassin -> priest -> necromancer -> hunter.
        receivedByBot2.length = 0;
        const { entity: dummy } = await waitDummySpawned(ctx, bot1);
        await castSlot(5, "hunter_rapid", dummy);
        return `cycled 6 jobs (${JOB_LABELS.map((j) => j[0]).join("->")}) + hunter slot 5 persisted`;
      },
      240_000
    );

    await ctx.step(
      "warrior_skills_and_fca1",
      async () => {
        receivedByBot2.length = 0;
        await switchJob("warrior", "ウォーリアー");
        await rcon(ctx, `give ${BOT1} minecraft:netherite_axe`);
        await equipHotbar(ctx, bot1, BOT1, "netherite_axe");
        await sendCommand("/elite souls 100", (text) => text.includes("ソウル") && text.includes("100"));

        const { entity: dummy } = await waitDummySpawned(ctx, bot1);
        await rcon(ctx, `tp ${BOT2} 10005.5 150 10000.5 90 0`);
        await bot2.lookAt(dummy.position.offset(0, 1.0, 0), true);

        // Warrior starters: slot 1=warrior_cleave, slot 3=warrior_guard, slot 4=warrior_ult
        await castSlot(1, "warrior_cleave", dummy);
        const dpsCleave = await waitDummyDpsPositive(ctx, "warrior_cleave");
        await castSlot(3, "warrior_guard", dummy);
        await ctx.sleep(250);
        const guardAbs = await playerAbsorption(ctx, BOT1);
        if (!(guardAbs > 0)) {
          throw new Error(`warrior_guard did not grant Absorption to ${BOT1}: abs=${guardAbs}`);
        }
        await castSlot(4, ["warrior_ult", "warrior_ult_evolved"], dummy);
        const dpsUlt = await waitDummyDpsPositive(ctx, "warrior_ult");
        await ctx.shot(bot1, "01-warrior-ult");
        return `warrior cleave dps=${dpsCleave} guard_abs=${guardAbs} ult dps=${dpsUlt} fca1=${receivedByBot2.map((p) => p.motionId).join(",")}`;
      },
      150_000
    );

    await ctx.step(
      "mage_elemental_reaction_sanctuary_and_ult",
      async () => {
        receivedByBot2.length = 0;
        await switchJob("mage", "メイジ");
        await rcon(ctx, `give ${BOT1} minecraft:blaze_rod`);
        await equipHotbar(ctx, bot1, BOT1, "blaze_rod");
        await sendCommand("/elite souls 100", (text) => text.includes("ソウル") && text.includes("100"));

        const { entity: dummy } = await waitDummySpawned(ctx, bot1);
        // Mage starters: slot 1=mage_fireball, slot 2=mage_frost_nova, slot 3=mage_sanctuary, slot 4=mage_ult
        // Trigger frost_nova via FCI1 ~500ms after fireball so Fire Aura (6s TTL) reacts cleanly without 11s chat gap.
        await castSlot(1, "mage_fireball", dummy);
        await castSlotFci1(2, "mage_frost_nova", dummy, 500);
        const dpsReact = await waitDummyDpsPositive(ctx, "mage_fireball+frost_nova");
        await castSlot(3, "mage_sanctuary", dummy);
        await castSlot(4, ["mage_ult", "mage_ult_evolved"], dummy);
        const dpsUlt = await waitDummyDpsPositive(ctx, "mage_ult");
        return `mage reaction dps=${dpsReact} ult dps=${dpsUlt} fca1=${receivedByBot2.map((p) => p.motionId).join(",")}`;
      },
      150_000
    );

    await ctx.step(
      "assassin_skills_and_fca1",
      async () => {
        receivedByBot2.length = 0;
        await switchJob("assassin", "アサシン");
        await equipHotbar(ctx, bot1, BOT1, "diamond_sword");
        await sendCommand("/elite souls 100", (text) => text.includes("ソウル") && text.includes("100"));

        const giveDetonate = await sendCommand(
          "/elite give assassin_detonate 1 common nostats",
          (text) => text.includes("付与")
        );
        if (!giveDetonate.includes("付与")) throw new Error(`elite give assassin_detonate failed: ${giveDetonate}`);
        await sendCommand("/combat migrate", (text) => text.includes("取り込"));
        await sendCommand(
          "/loadout set 3 assassin_detonate",
          (text) => text.includes("スロット 3") && text.includes("assassin_detonate")
        );

        const { entity: dummy } = await waitDummySpawned(ctx, bot1);
        // Assassin slots: 1=assassin_shadow_step, 2=assassin_venom, 3=assassin_detonate, 4=assassin_ult
        // Trigger detonate via FCI1 ~500ms after venom so venom (6s TTL) detonates cleanly without 11s chat gap.
        await castSlot(1, "assassin_shadow_step", dummy);
        await castSlot(2, "assassin_venom", dummy);
        await castSlotFci1(3, "assassin_detonate", dummy, 500);
        await castSlot(4, ["assassin_ult", "assassin_ult_evolved"], dummy);
        const dpsUlt = await waitDummyDpsPositive(ctx, "assassin_ult");
        return `assassin dps=${dpsUlt} fca1=${receivedByBot2.map((p) => p.motionId).join(",")}`;
      },
      180_000
    );

    await ctx.step(
      "priest_party_heal_aegis_souls_and_ult",
      async () => {
        receivedByBot2.length = 0;
        await switchJob("priest", "プリースト");
        await rcon(ctx, `give ${BOT1} minecraft:mace`);
        await equipHotbar(ctx, bot1, BOT1, "mace");
        await sendCommand("/elite souls 60", (text) => text.includes("ソウル") && text.includes("60"));

        // Remove setup regen/resistance on fugubot2 so party heal & aegis effects are directly measurable.
        await rcon(ctx, `effect clear ${BOT2}`);
        await rcon(ctx, `tp ${BOT2} 10002.5 150 10000.5 90 0`);
        await ctx.sleep(250);
        await rcon(ctx, `damage ${BOT2} 6`);
        await ctx.sleep(200);
        const damagedHp = await playerHealth(ctx, BOT2);
        if (!(damagedHp < 19.5)) {
          throw new Error(`expected ${BOT2} damaged below 19.5 HP before priest_heal, got ${damagedHp}`);
        }

        const statusBefore = await sendCommand(
          "/combat status",
          (text) => text.includes("[Combat]") && text.includes("ソウル:")
        );
        const soulsBefore = parseSoulsFromStatus(statusBefore);

        const { entity: dummy } = await waitDummySpawned(ctx, bot1);
        // Priest starters: 1=priest_heal, 2=priest_smite, 3=priest_aegis, 4=priest_ult
        await castSlot(1, "priest_heal", dummy);
        await ctx.sleep(400);
        const healedHp = await playerHealth(ctx, BOT2);
        if (!(healedHp > damagedHp + 0.5)) {
          throw new Error(`priest_heal did not heal ${BOT2}: before=${damagedHp} after=${healedHp}`);
        }

        const statusAfterHeal = await sendCommand(
          "/combat status",
          (text) => text.includes("[Combat]") && text.includes("ソウル:")
        );
        const soulsAfterHeal = parseSoulsFromStatus(statusAfterHeal);
        if (!(soulsAfterHeal > soulsBefore)) {
          throw new Error(`priest_heal did not grant souls to ${BOT1}: before=${soulsBefore} after=${soulsAfterHeal}`);
        }

        await castSlot(3, "priest_aegis", dummy);
        await ctx.sleep(400);
        const aegisAbs = await playerAbsorption(ctx, BOT2);
        const bot2Effects = await rcon(ctx, `data get entity ${BOT2} active_effects`);
        if (!(aegisAbs > 0) && !bot2Effects.includes("absorption") && !bot2Effects.includes("resistance")) {
          throw new Error(`priest_aegis did not buff ${BOT2}: abs=${aegisAbs} effects=${bot2Effects}`);
        }

        await castSlot(4, ["priest_ult", "priest_ult_evolved"], dummy);
        const dpsUlt = await waitDummyDpsPositive(ctx, "priest_ult");
        return `priest heal ${damagedHp.toFixed(1)}->${healedHp.toFixed(1)} souls ${soulsBefore}->${soulsAfterHeal} aegis_abs=${aegisAbs} ult dps=${dpsUlt}`;
      },
      180_000
    );

    await ctx.step(
      "necromancer_safe_minion_lifecycle_and_ult",
      async () => {
        receivedByBot2.length = 0;
        await switchJob("necromancer", "ネクロマンサー");
        await rcon(ctx, `give ${BOT1} minecraft:netherite_hoe`);
        await equipHotbar(ctx, bot1, BOT1, "netherite_hoe");
        await sendCommand("/elite souls 100", (text) => text.includes("ソウル") && text.includes("100"));

        // Clear resistance/regen on bot1 & bot2 so any unintended minion hit would visibly reduce HP.
        await rcon(ctx, `effect clear ${BOT1}`);
        await rcon(ctx, `effect clear ${BOT2}`);
        await rcon(ctx, `tp ${BOT2} 10003.5 150 10000.5 90 0`);
        const bot1HpBefore = await playerHealth(ctx, BOT1);
        const bot2HpBefore = await playerHealth(ctx, BOT2);

        const { entity: dummy } = await waitDummySpawned(ctx, bot1);
        // Necromancer starters: 1=necromancer_summon, 4=necromancer_ult
        await castSlot(1, "necromancer_summon", dummy);
        await ctx.sleep(600);
        const summonExists = await rcon(
          ctx,
          `execute at ${BOT1} if entity @e[tag=${MINION_TAG},distance=..25]`
        );
        if (!/passed/i.test(summonExists)) {
          throw new Error(`necromancer_summon did not spawn ${MINION_TAG}: ${summonExists}`);
        }

        await castSlot(4, ["necromancer_ult", "necromancer_ult_evolved"], dummy);
        await ctx.sleep(1_500);
        const ultMinionExists = await rcon(
          ctx,
          `execute at ${BOT1} if entity @e[tag=${MINION_TAG},distance=..25]`
        );
        if (!/passed/i.test(ultMinionExists)) {
          throw new Error(`necromancer_ult had no active ${MINION_TAG}: ${ultMinionExists}`);
        }
        const bot1HpAfter = await playerHealth(ctx, BOT1);
        const bot2HpAfter = await playerHealth(ctx, BOT2);
        if (bot1HpAfter < bot1HpBefore - 0.5 || bot2HpAfter < bot2HpBefore - 0.5) {
          throw new Error(
            `minion harmed player: bot1 ${bot1HpBefore}->${bot1HpAfter}, bot2 ${bot2HpBefore}->${bot2HpAfter}`
          );
        }
        await ctx.shot(bot1, "02-necromancer-minions");

        // Switch to LIFE mode -> NecroMinionManager tick (0.5s) must cleanly despawn all minions.
        await sendCommand("/combat mode life");
        const deadline = Date.now() + 5_000;
        let unlessMinions = "";
        let despawned = false;
        while (Date.now() < deadline) {
          unlessMinions = await rcon(ctx, `execute unless entity @e[tag=${MINION_TAG}]`);
          if (/passed/i.test(unlessMinions)) {
            despawned = true;
            break;
          }
          await ctx.sleep(300);
        }
        if (!despawned) {
          throw new Error(`minions did not despawn after /combat mode life: ${unlessMinions}`);
        }

        const dummyHp = await entityHealth(ctx, DUMMY_TAG);
        return `minions spawned, safe for bot1/bot2, despawned on LIFE mode; dummy hp=${dummyHp} fca1=${receivedByBot2.map((p) => p.motionId).join(",")}`;
      },
      180_000
    );

    await ctx.step(
      "cleanup",
      async () => {
        await rcon(ctx, `kill @e[tag=${MINION_TAG}]`);
        await rcon(ctx, `kill @e[tag=${STUDIO_DUMMY_TAG}]`);
        await rcon(ctx, `kill @e[tag=${DUMMY_TAG}]`);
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
        return "cleaned minions, dummies, inventories, arena, and deop";
      },
      90_000
    );
  } finally {
    try {
      await rcon(ctx, `kill @e[tag=${MINION_TAG}]`);
    } catch {
      // best-effort minion cleanup
    }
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
      await rcon(ctx, "fill 9990 149 9990 10010 155 10010 minecraft:air");
    } catch {
      // best-effort arena floor cleanup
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
