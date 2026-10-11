// Catch-up bonus on the verify server (B-072). Restores /difficulty setday and
// each bot's /progress set value before exit. Console RCON runs the commands, so
// the 11s player-command gap does not apply.
//
// Day 11 with the locked defaults (grace 3, 500 XP/day) expects 4000 lifetime XP.
// A player on that curve gets +25% at 0 XP, +12.5% at 2000, and nothing at 4000.
// Paper 26.2 fires PlayerExpChangeEvent from experience orbs only, so the
// bonus is checked by picking up one Value=200 orb, not by /xp add.
// Four arrows in the zombie's hand are an exact +1 at 25% (no roll). The zombie
// is tagged boss so LevelledMobs leaves it alone, and is not a hunt boss.

export const budgetMs = 11 * 60 * 1000;

const BOTS = ["fugubot1", "fugubot2", "fugubot3"];

function lastNumber(text) {
  const nums = String(text).match(/-?\d+(?:\.\d+)?/g);
  if (!nums) return null;
  return Number(nums[nums.length - 1]);
}

function dayFromStatus(text) {
  const match = String(text).match(/Day\s+(\d+)/i);
  if (!match) return null;
  return Number(match[1]);
}

function strip(text) {
  return String(text ?? "").replace(/§./g, "");
}

function expectedPct(progress, expected) {
  if (!(expected > 0) || progress >= expected) return 0;
  const pct = 25 * (1 - progress / expected);
  const rounded = Math.round(pct * 10) / 10;
  return rounded <= 0 ? 0 : rounded;
}

function parseCatchUp(text) {
  const raw = strip(text);
  const pct = raw.match(/追いつき \+(\d+(?:\.\d+)?)%/);
  const nums = raw.match(/進捗 (\d+) \/ 目安 (\d+)/);
  return {
    raw,
    afk: raw.includes("放置しているあいだは増えない"),
    pct: pct ? Number(pct[1]) : 0,
    progress: nums ? Number(nums[1]) : null,
    expected: nums ? Number(nums[2]) : null,
  };
}

export async function run(ctx) {
  const bots = {};
  const originalXp = {};
  let platform = null;
  let originalDay = null;
  let difficulty = null;
  let difficultyChanged = false;
  let mobLoot = null;
  let mobLootChanged = false;
  let failure = null;

  async function rcon(command) {
    return strip(await ctx.rcon.command(command));
  }

  async function swing(name) {
    const bot = bots[name];
    if (!bot || typeof bot.swingArm !== "function") {
      throw new Error(`cannot swing ${name}`);
    }
    await bot.swingArm("right");
  }

  async function xpTotal(name) {
    const raw = await rcon(`data get entity ${name} XpTotal`);
    return { raw, value: lastNumber(raw) };
  }

  async function readProgress(name) {
    const parsed = parseCatchUp(await rcon(`progress ${name}`));
    if (parsed.progress == null || parsed.expected == null) {
      throw new Error(`progress line missing: ${parsed.raw}`);
    }
    return parsed;
  }

  async function placePlatform() {
    const spots = [
      [25000, 200, 25000],
      [25000, 140, 25000],
      [20000, 180, 20000],
    ];
    for (const [x, y, z] of spots) {
      await rcon(`tp fugubot1 ${x} ${y} ${z}`);
      await ctx.sleep(400);
      const below = await rcon("execute at fugubot1 if block ~ ~-1 ~ minecraft:air");
      const feet = await rcon("execute at fugubot1 if block ~ ~ ~ minecraft:air");
      const head = await rcon("execute at fugubot1 if block ~ ~1 ~ minecraft:air");
      ctx.note(`spot ${x} ${y} ${z}: ${below} | ${feet} | ${head}`);
      if (![below, feet, head].every((line) => /passed/i.test(line))) continue;
      platform = { x1: x - 4, y: y - 1, z1: z - 4, x2: x + 4, z2: z + 4, x, z, feet: y };
      await rcon(`tp fugubot1 ${x + 0.5} ${y + 4} ${z + 0.5}`);
      await rcon(`tp fugubot2 ${x + 0.5} ${y + 4} ${z + 1.5}`);
      await rcon(`tp fugubot3 ${x + 0.5} ${y + 4} ${z + 2.5}`);
      await rcon(
        `fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:stone`
      );
      await standOnPlatform();
      await ctx.sleep(400);
      return `${x} ${y} ${z}`;
    }
    throw new Error("no clear spot for the catch-up platform");
  }

  async function standOnPlatform() {
    if (!platform) return;
    const { x, z, feet } = platform;
    await rcon(`tp fugubot1 ${x + 0.5} ${feet} ${z + 0.5}`);
    await rcon(`tp fugubot2 ${x + 3.5} ${feet} ${z + 0.5}`);
    await rcon(`tp fugubot3 ${x + 0.5} ${feet} ${z + 3.5}`);
  }

  async function assertGain(name, startXp, delta) {
    const set = await rcon(`progress set ${name} ${startXp}`);
    if (!set.includes("にした")) throw new Error(`set ${name}: ${set}`);
    await swing(name);
    if (platform) {
      const { x, y, z, feet } = platform;
      let park = 1;
      for (const other of BOTS) {
        if (other === name) {
          await rcon(`tp ${name} ${x + 0.5} ${feet} ${z + 0.5}`);
        } else {
          const px = x + 40 * park;
          park += 1;
          await rcon(`setblock ${px} ${y} ${z} minecraft:stone`);
          await rcon(`tp ${other} ${px + 0.5} ${feet} ${z + 0.5}`);
        }
      }
    }
    await ctx.sleep(400);
    await rcon(`execute at ${name} run kill @e[type=experience_orb,distance=..48]`);
    const before = await xpTotal(name);
    const summoned = await rcon(
      `execute at ${name} run summon minecraft:experience_orb ~ ~0.4 ~ {Value:200,Count:1}`
    );
    const deadline = Date.now() + 8_000;
    let after = before;
    let pulled = "";
    let near = "";
    while (Date.now() < deadline) {
      pulled = await rcon(
        `execute at ${name} run tp @e[type=minecraft:experience_orb,distance=..48,limit=1,sort=nearest] ~ ~0.4 ~`
      );
      await ctx.sleep(250);
      after = await xpTotal(name);
      if (before.value != null && after.value != null && after.value !== before.value) break;
      near = await rcon(`execute at ${name} if entity @e[type=minecraft:experience_orb,distance=..2]`);
    }
    await rcon(`execute at ${name} run kill @e[type=experience_orb,distance=..48]`);
    if (platform) {
      const { x, y, z } = platform;
      await rcon(`setblock ${x + 40} ${y} ${z} minecraft:air`);
      await rcon(`setblock ${x + 80} ${y} ${z} minecraft:air`);
      await standOnPlatform();
    }
    const prog = await readProgress(name);
    ctx.note(
      `${name} start=${startXp} XpTotal ${before.raw} -> ${after.raw} orb=${summoned} pull=${pulled} near=${near} ledger=${prog.progress}`
    );
    if (before.value == null || after.value == null) {
      throw new Error(`${name} XpTotal not numeric: ${before.raw} -> ${after.raw}`);
    }
    if (after.value - before.value !== delta) {
      throw new Error(`${name} XpTotal +${after.value - before.value} expected +${delta}`);
    }
    if (prog.progress !== startXp + delta) {
      throw new Error(`${name} ledger ${prog.progress} expected ${startXp + delta}`);
    }
    return `+${delta}`;
  }

  async function equipArrows() {
    const sel = "@e[type=minecraft:zombie,tag=fugu_cu,limit=1]";
    const replaced = await rcon(`item replace entity ${sel} weapon.mainhand with minecraft:arrow 4`);
    ctx.note(`item replace: ${replaced}`);
    if (/unknown|incorrect|error/i.test(replaced)) {
      throw new Error(`item replace: ${replaced}`);
    }
    let merged = await rcon(`data merge entity ${sel} {drop_chances:{mainhand:1.0f}}`);
    if (/unknown|incorrect|error/i.test(merged)) {
      merged = await rcon(`data merge entity ${sel} {HandDropChances:[1.0f,0.0f]}`);
    }
    if (/unknown|incorrect|error/i.test(merged)) {
      throw new Error(`drop chance: ${merged}`);
    }
    const hand = await rcon(`data get entity ${sel} equipment.mainhand.id`);
    ctx.note(`drop chance: ${merged}`);
    ctx.note(`hand: ${hand}`);
    if (!String(hand).includes("arrow")) {
      const legacy = await rcon(`data get entity ${sel} HandItems[0].id`);
      ctx.note(`hand legacy: ${legacy}`);
      if (!String(legacy).includes("arrow")) {
        throw new Error(`zombie has no arrows: ${hand} | ${legacy}`);
      }
    }
  }

  async function killZombie(name, refresh) {
    if (refresh) {
      await swing(name);
      await ctx.sleep(300);
    }
    for (let i = 0; i < 6; i++) {
      const alive = await rcon("execute if entity @e[type=minecraft:zombie,tag=fugu_cu,limit=1]");
      if (!/passed/i.test(alive)) return;
      const hit = await rcon(
        `damage @e[type=minecraft:zombie,tag=fugu_cu,limit=1] 200 minecraft:player_attack by ${name}`
      );
      ctx.note(`damage ${name}: ${hit}`);
      await ctx.sleep(250);
    }
    const still = await rcon("execute if entity @e[type=minecraft:zombie,tag=fugu_cu,limit=1]");
    if (/passed/i.test(still)) throw new Error("zombie still alive");
  }

  async function arrowCount(name) {
    await ctx.sleep(500);
    await rcon(`execute at ${name} run tag @e[type=item,distance=..8] add fugu_cu_drop`);
    let ground = 0;
    for (let i = 0; i < 12; i++) {
      const idRaw = await rcon("data get entity @e[type=item,tag=fugu_cu_drop,limit=1] Item.id");
      if (/No entity|Found no|Could not find|ありません/i.test(idRaw)) break;
      if (/does not have|doesn't have|Unknown|invalid/i.test(idRaw)) {
        throw new Error(`item id path: ${idRaw}`);
      }
      const countRaw = await rcon("data get entity @e[type=item,tag=fugu_cu_drop,limit=1] Item.count");
      const count = lastNumber(countRaw);
      if (String(idRaw).includes("arrow")) {
        if (count == null) throw new Error(`arrow count: ${countRaw}`);
        ground += count;
      }
      await rcon("kill @e[type=item,tag=fugu_cu_drop,limit=1]");
    }
    const heldRaw = await rcon(`clear ${name} minecraft:arrow 0`);
    let held = 0;
    if (/no items were found/i.test(heldRaw)) {
      held = 0;
    } else {
      const matched = heldRaw.match(/Found (\d+) matching/);
      if (!matched) throw new Error(`arrow query: ${heldRaw}`);
      held = Number(matched[1]);
    }
    ctx.note(`${name} arrows ground=${ground} held=${held} query=${heldRaw}`);
    return ground + held;
  }

  async function arrowsFor(name, startXp, refresh) {
    const set = await rcon(`progress set ${name} ${startXp}`);
    if (!set.includes("にした")) throw new Error(`set ${name}: ${set}`);
    await rcon(`clear ${name} minecraft:arrow`);
    await rcon("kill @e[tag=fugu_cu]");
    await rcon(`execute at ${name} run kill @e[type=item,distance=..12]`);
    const summoned = await rcon(
      `execute at ${name} run summon minecraft:zombie ~1 ~ ~ {Tags:["fugu_cu","boss"],NoAI:1b,NoGravity:1b,PersistenceRequired:1b,CanPickUpLoot:0b,Health:40f}`
    );
    ctx.note(`summon ${name}: ${summoned}`);
    if (/error|unknown|incorrect|failed|失敗/i.test(summoned)) {
      throw new Error(`summon: ${summoned}`);
    }
    await ctx.sleep(1500);
    await equipArrows();
    await killZombie(name, refresh);
    const arrows = await arrowCount(name);
    await rcon("kill @e[tag=fugu_cu]");
    ctx.note(`${name} xp=${startXp} refresh=${refresh} arrows=${arrows}`);
    return arrows;
  }

  try {
    await ctx.step("catch-up loaded", async () => {
      const line = await ctx.log.waitFor(/catch-up on max=25% perDay=500 grace=3/, 30_000);
      return line.match(/catch-up on max=25% perDay=500 grace=3/)[0];
    }, 40_000);

    await ctx.step("read operating day", async () => {
      const status = await rcon("difficulty status");
      originalDay = dayFromStatus(status);
      ctx.note(`difficulty status: ${status}`);
      if (!originalDay) throw new Error(`could not read day from: ${status}`);
      return `day=${originalDay}`;
    });

    await ctx.step("set day 11", async () => {
      const set = await rcon("difficulty setday 11");
      const status = await rcon("difficulty status");
      ctx.note(`setday: ${set}`);
      if (dayFromStatus(status) !== 11) throw new Error(`status not day 11: ${status}`);
      return "day=11";
    });

    await ctx.step(
      "join bots",
      async () => {
        const difficultyRaw = await rcon("difficulty");
        difficulty = difficultyRaw.match(/\b(peaceful|easy|normal|hard)\b/i);
        difficulty = difficulty ? difficulty[1].toLowerCase() : null;
        ctx.note(`difficulty raw: ${difficultyRaw}`);
        if (difficulty === "peaceful") {
          await rcon("difficulty easy");
          difficultyChanged = true;
          ctx.note("difficulty peaceful -> easy so the zombie stays");
        }
        const loot = await rcon("gamerule doMobLoot");
        ctx.note(`doMobLoot raw: ${loot}`);
        if (/false/i.test(loot)) {
          mobLoot = "false";
          mobLootChanged = true;
          await rcon("gamerule doMobLoot true");
        } else if (/true/i.test(loot)) {
          mobLoot = "true";
        } else {
          ctx.note("doMobLoot is not a gamerule on this server; mob loot left as the world already has it");
        }
        for (const name of BOTS) {
          bots[name] = await ctx.bots.join(name, 90_000);
          bots[name].physicsEnabled = false;
          await rcon(`gamemode survival ${name}`);
          await rcon(`clear ${name}`);
        }
        const spot = await placePlatform();
        return `difficulty=${difficulty} loot=${mobLoot} spot=${spot}`;
      },
      180_000
    );

    await ctx.step("curve matches day 11", async () => {
      const bits = [];
      for (const name of BOTS) {
        const parsed = await readProgress(name);
        originalXp[name] = parsed.progress;
        const want = expectedPct(parsed.progress, parsed.expected);
        ctx.note(`${name}: ${parsed.raw}`);
        if (parsed.expected !== 4000) {
          throw new Error(`${name} 目安 ${parsed.expected} expected 4000`);
        }
        if (Math.abs(parsed.pct - want) > 0.05) {
          throw new Error(`${name} +${parsed.pct}% expected +${want}% at ${parsed.progress}/4000`);
        }
        bits.push(`${name}=${parsed.progress}->+${parsed.pct}%`);
      }
      return bits.join(" ");
    });

    await ctx.step("xp bonus fades", async () => {
      const behind = await assertGain("fugubot1", 0, 250);
      const half = await assertGain("fugubot3", 2000, 225);
      const caught = await assertGain("fugubot2", 4000, 200);
      return `behind ${behind} half ${half} caught ${caught}`;
    }, 90_000);

    await ctx.step("drops bonus only while behind", async () => {
      const behind = await arrowsFor("fugubot1", 0, true);
      if (behind !== 5) throw new Error(`behind arrows ${behind} expected 5`);
      try {
        await bots.fugubot2.lookAt(bots.fugubot1.entity.position.offset(1, 0.5, 0));
      } catch (err) {
        ctx.note(`look: ${err.message}`);
      }
      await ctx.shot(bots.fugubot2, "追いつきドロップ");
      const caught = await arrowsFor("fugubot2", 4000, true);
      if (caught !== 4) throw new Error(`caught-up arrows ${caught} expected 4`);
      return `behind=${behind} caught=${caught}`;
    }, 90_000);

    await ctx.step(
      "idle player gets no drop bonus",
      async () => {
        const set = await rcon("progress set fugubot3 0");
        if (!set.includes("にした")) throw new Error(`set fugubot3: ${set}`);
        await ctx.sleep(70_000);
        const parsed = await readProgress("fugubot3");
        ctx.note(`idle: ${parsed.raw}`);
        if (!parsed.afk) throw new Error(`expected idle line: ${parsed.raw}`);
        if (parsed.pct !== 25) throw new Error(`idle rate +${parsed.pct}% expected +25%`);
        const arrows = await arrowsFor("fugubot3", 0, false);
        if (arrows !== 4) throw new Error(`idle arrows ${arrows} expected 4`);
        return `idle arrows=${arrows}`;
      },
      120_000
    );
  } catch (err) {
    failure = err;
    throw err;
  } finally {
    const problems = [];
    try {
      await ctx.rcon.command("kill @e[tag=fugu_cu]");
      await ctx.rcon.command("kill @e[type=item,tag=fugu_cu_drop]");
    } catch (err) {
      problems.push(`kill: ${err.message}`);
    }
    if (platform) {
      try {
        await ctx.rcon.command(
          `fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:air`
        );
      } catch (err) {
        problems.push(`platform: ${err.message}`);
      }
    }
    for (const name of Object.keys(originalXp)) {
      try {
        const back = strip(await ctx.rcon.command(`progress set ${name} ${originalXp[name]}`));
        ctx.note(`restore xp ${name}=${originalXp[name]}: ${back}`);
        if (!back.includes("にした")) problems.push(`xp ${name}: ${back}`);
      } catch (err) {
        problems.push(`xp ${name}: ${err.message}`);
      }
    }
    if (originalDay != null) {
      try {
        const restored = strip(await ctx.rcon.command(`difficulty setday ${originalDay}`));
        const status = strip(await ctx.rcon.command("difficulty status"));
        ctx.note(`restored setday: ${restored}`);
        ctx.note(`restored status: ${status}`);
        if (dayFromStatus(status) !== originalDay) problems.push(`day: ${status}`);
      } catch (err) {
        problems.push(`day: ${err.message}`);
      }
    }
    if (difficultyChanged && difficulty) {
      try {
        await ctx.rcon.command(`difficulty ${difficulty}`);
      } catch (err) {
        problems.push(`difficulty: ${err.message}`);
      }
    }
    if (mobLootChanged && mobLoot) {
      try {
        await ctx.rcon.command(`gamerule doMobLoot ${mobLoot}`);
      } catch (err) {
        problems.push(`doMobLoot: ${err.message}`);
      }
    }
    if (problems.length) {
      const msg = problems.join(" | ");
      if (failure) ctx.note(`RESTORE FAILED: ${msg}`);
      else throw new Error(msg);
    }
  }
}
