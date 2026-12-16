// B-131 (Phase 1): FuguCombat reborn P1 live verification.
// Covers: hunter class & virtual storage, LIFE/COMBAT mode switching, paper skill migration
// + autoequip, training dummy placement & survival/DPS hologram, and crossbow-free 3-wave Ult.
// Player chat commands stay 11 seconds apart (command-spam-threshold-seconds=10).

export const budgetMs = 6 * 60 * 1000;

const BOT = "fugubot1";
const COMMAND_GAP_MS = 11_000;
const DUMMY_TAG = "fugu_combat_training_dummy";
const RAVAGER_TAG = "fugu_combat_p1_ravager";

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
      `execute at ${BOT} run data get entity @e[tag=${tag},limit=1] Health`
    )
  );
}

function parseCombatStatus(line) {
  const clean = strip(line);
  const job = (/ジョブ:([^/\s]+)/.exec(clean) || [])[1] ?? null;
  const mode = (/モード:([^/\s]+)/.exec(clean) || [])[1] ?? null;
  const storage = Number((/仮想倉庫:(\d+)/.exec(clean) || [])[1]);
  const paper = Number((/紙:(\d+)/.exec(clean) || [])[1]);
  return { raw: clean, job, mode, storage, paper };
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
  let initialStorageCount = 0;

  async function waitCommandGap() {
    const wait = lastCommandAt + COMMAND_GAP_MS - Date.now();
    if (wait > 0) await ctx.sleep(wait);
  }

  async function sendCommand(command, predicate = null, timeoutMs = 15_000) {
    await waitCommandGap();
    lastCommandAt = Date.now();
    if (!predicate) {
      bot.chat(command);
      await ctx.sleep(500);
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

  try {
    await ctx.step(
      "join bot",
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
        await rcon(ctx, `kill @e[tag=${RAVAGER_TAG}]`);
        await rcon(ctx, `execute at ${BOT} run kill @e[type=!player,distance=..30]`);
        return `${BOT} joined and arena prepared`;
      },
      120_000
    );

    await ctx.step(
      "select hunter & virtual storage check",
      async () => {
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
        if (status.paper !== 0) {
          throw new Error(`expected 0 paper skills in inventory, got: ${status.raw}`);
        }
        const loosePapers = bot.inventory
          .items()
          .filter((item) => item.name === "paper" || item.name === "nether_star");
        if (loosePapers.length > 0) {
          throw new Error(`unexpected paper/star items in inventory: ${loosePapers.length}`);
        }
        initialStorageCount = status.storage;
        return `${classReply} | ${status.raw}`;
      },
      60_000
    );

    await ctx.step(
      "mode switch",
      async () => {
        await sendCommand("/combat mode combat");
        const combatStatus = parseCombatStatus(
          await sendCommand(
            "/combat status",
            (text) => text.includes("[Combat]") && text.includes("モード:")
          )
        );
        if (combatStatus.mode !== "戦闘モード") {
          throw new Error(`expected 戦闘モード, got: ${combatStatus.raw}`);
        }

        await sendCommand("/combat mode life");
        const lifeStatus = parseCombatStatus(
          await sendCommand(
            "/combat status",
            (text) => text.includes("[Combat]") && text.includes("モード:")
          )
        );
        if (lifeStatus.mode !== "生活モード") {
          throw new Error(`expected 生活モード, got: ${lifeStatus.raw}`);
        }

        await sendCommand("/combat mode combat");
        return `verified ${combatStatus.mode} -> ${lifeStatus.mode} -> 戦闘モード`;
      },
      90_000
    );

    await ctx.step(
      "paper skill migration & high rarity priority",
      async () => {
        const giveReply = await sendCommand(
          "/elite give hunter_rapid 5 legendary nostats",
          (text) => text.includes("付与") || text.includes("失敗") || text.includes("未知")
        );
        if (!giveReply.includes("付与")) {
          throw new Error(`elite give failed: ${giveReply}`);
        }

        const migrateReply = await sendCommand(
          "/combat migrate",
          (text) => text.includes("取り込")
        );
        if (!migrateReply.includes("仮想倉庫へ取り込みました")) {
          throw new Error(`migrate failed: ${migrateReply}`);
        }

        const equipReply = await sendCommand(
          "/combat autoequip",
          (text) => text.includes("自動装備")
        );
        if (!equipReply.includes("自動装備しました")) {
          throw new Error(`autoequip failed: ${equipReply}`);
        }

        const status = parseCombatStatus(
          await sendCommand(
            "/combat status",
            (text) => text.includes("[Combat]") && text.includes("仮想倉庫:")
          )
        );
        if (!Number.isFinite(status.storage) || status.storage <= initialStorageCount) {
          throw new Error(
            `storage did not increase (${initialStorageCount} -> ${status.storage}): ${status.raw}`
          );
        }
        if (status.paper !== 0) {
          throw new Error(`paper skills remain after migrate: ${status.raw}`);
        }
        return `storage ${initialStorageCount} -> ${status.storage} | ${equipReply}`;
      },
      90_000
    );

    await ctx.step(
      "place training dummy & screenshot 1",
      async () => {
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
        await ctx.sleep(250);
        // Protocol 26.1 through Via rejects numeric hand=0 in mineflayer activateBlock/placeBlock.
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

        const { entity } = await waitDummySpawned(ctx, bot);
        const customName = await rcon(
          ctx,
          `execute at ${BOT} run data get entity @e[tag=${DUMMY_TAG},limit=1] CustomName`
        );
        if (!customName.includes("かかし")) {
          throw new Error(`dummy CustomName missing: ${customName}`);
        }

        await rcon(ctx, `tp ${BOT} 10000.5 150 10000.5 0 8`);
        await bot.lookAt(entity.position.offset(0, 1.0, 0), true);
        await ctx.sleep(500);
        await ctx.shot(bot, "01-dummy-placed");
        return `dummy spawned at ${entity.position.x.toFixed(1)},${entity.position.y.toFixed(1)},${entity.position.z.toFixed(1)}`;
      },
      90_000
    );

    await ctx.step(
      "attack dummy with sword & rapid skill + screenshot 2",
      async () => {
        await rcon(ctx, `clear ${BOT}`);
        await rcon(ctx, `give ${BOT} minecraft:diamond_sword`);
        await rcon(ctx, `tp ${BOT} 10000.5 150 10001.2 0 5`);
        await ctx.sleep(250);
        await equipHotbar(ctx, bot, "diamond_sword");

        const { entity: dummy } = await waitDummySpawned(ctx, bot);
        // Wait for command gap BEFORE the attack burst so sword + rapid stay in the same 5s DPS window.
        await waitCommandGap();
        await bot.lookAt(dummy.position.offset(0, 1.0, 0), true);
        await ctx.sleep(150);
        bot._client.write("arm_animation", { hand: "main_hand" });
        bot._client.write("attack", { entityId: dummy.id });
        await ctx.sleep(250);
        lastCommandAt = Date.now();
        bot.chat("/fuguskill 1");

        await ctx.sleep(1_500);

        const existsReply = await rcon(
          ctx,
          `execute at ${BOT} if entity @e[tag=${DUMMY_TAG},distance=..12]`
        );
        if (!/passed/i.test(existsReply)) {
          throw new Error(`dummy was destroyed or missing: ${existsReply}`);
        }
        const dummyHp = await entityHealth(ctx, DUMMY_TAG);
        if (!Number.isFinite(dummyHp) || dummyHp <= 0) {
          throw new Error(`dummy health invalid: ${dummyHp}`);
        }

        const customNameRaw = await rcon(
          ctx,
          `execute at ${BOT} run data get entity @e[tag=${DUMMY_TAG},limit=1] CustomName`
        );
        const dpsMatch = /DPS\s+([0-9]+(?:\.[0-9]+)?)/.exec(customNameRaw);
        if (!dpsMatch || !(Number(dpsMatch[1]) > 0.0)) {
          throw new Error(`dummy DPS hologram invalid: ${customNameRaw}`);
        }

        await bot.lookAt(dummy.position.offset(0, 1.1, 0), true);
        await ctx.sleep(400);
        await ctx.shot(bot, "02-dummy-dps");
        return `dummy alive hp=${dummyHp} dps=${dpsMatch[1]}`;
      },
      60_000
    );

    await ctx.step(
      "crossbow-free ult test on live mob",
      async () => {
        const crossbows = bot.inventory.items().filter((i) => i.name === "crossbow");
        if (crossbows.length > 0) {
          throw new Error("crossbow unexpectedly present in inventory");
        }
        await rcon(ctx, `tp ${BOT} 10000.5 150 10000.5 0 0`);
        await rcon(
          ctx,
          `summon minecraft:ravager 10000.5 150 10005.0 {NoAI:1b,Silent:1b,PersistenceRequired:1b,Tags:["${RAVAGER_TAG}"]}`
        );
        await rcon(
          ctx,
          `execute at ${BOT} run data merge entity @e[tag=${RAVAGER_TAG},limit=1] {Health:100f}`
        );
        await ctx.sleep(300);
        const beforeHp = await entityHealth(ctx, RAVAGER_TAG);
        if (!Number.isFinite(beforeHp) || beforeHp < 50) {
          throw new Error(`ravager initial health unexpected: ${beforeHp}`);
        }

        const soulReply = await sendCommand(
          "/elite souls 100",
          (text) => text.includes("ソウル")
        );
        if (!soulReply.includes("100")) {
          throw new Error(`souls setup failed: ${soulReply}`);
        }

        await waitCommandGap();
        await equipHotbar(ctx, bot, "diamond_sword");
        await rcon(ctx, `tp ${BOT} 10000.5 150 10000.5 0 0`);
        await ctx.sleep(200);
        lastCommandAt = Date.now();
        bot.chat("/fuguskill 4");

        await ctx.sleep(1_500);
        const afterHp = await entityHealth(ctx, RAVAGER_TAG);
        if (!Number.isFinite(afterHp)) {
          throw new Error(`ravager health after ult unreadable: ${afterHp}`);
        }
        const dealt = beforeHp - afterHp;
        if (dealt < 18.0) {
          throw new Error(
            `crossbow-free 3-wave ult damage too low: ${beforeHp.toFixed(1)} -> ${afterHp.toFixed(1)} (dealt=${dealt.toFixed(1)})`
          );
        }

        await ctx.shot(bot, "03-combat-skill-cast");
        return `ravager ${beforeHp.toFixed(1)} -> ${afterHp.toFixed(1)} (dealt=${dealt.toFixed(1)})`;
      },
      60_000
    );

    await ctx.step(
      "cleanup",
      async () => {
        await rcon(ctx, `kill @e[tag=${DUMMY_TAG}]`);
        await rcon(ctx, `kill @e[tag=${RAVAGER_TAG}]`);
        await rcon(ctx, `execute at ${BOT} run kill @e[type=!player,distance=..30]`);
        await rcon(ctx, "forceload remove 9990 9990 10010 10010");
        await rcon(ctx, `deop ${BOT}`);
        opped = false;
        return "cleaned dummy, mobs, forceload, and deop";
      },
      30_000
    );
  } finally {
    try {
      await rcon(ctx, `kill @e[tag=${DUMMY_TAG}]`);
    } catch {
      // best-effort dummy cleanup
    }
    try {
      await rcon(ctx, `kill @e[tag=${RAVAGER_TAG}]`);
    } catch {
      // best-effort mob cleanup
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
