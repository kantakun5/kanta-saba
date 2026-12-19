import { createHunt } from "../lib/hunt-obs.mjs";

export const budgetMs = 10 * 60 * 1000;

export const configSwaps = [
  {
    target: "plugins/FuguRpg/config.yml",
    overlay: "overlays/b275-hunt-debug.yml",
  },
];

// B-275 Lane B4: live verification of the common boss stance gauge on Nikillum
// with production defaults (+2 normal / 100 -> 3s break x1.5 / 20s lock).
// Each /damage player_attack hit must log exactly one NORMAL gain of +2.0.

const DAMAGE =
  "damage @e[tag=fugu_hunt_boss,limit=1] 0.5 minecraft:player_attack by fugubot1";
const BOSS = "nikillum";

function isGain(line) {
  // hunt-obs parseDebug overwrites fields.kind with the "kind=<gainKind>" token,
  // so gain lines are identified by event=gain + boss=<id> (kind holds NORMAL/...).
  return line.event === "gain" && line.boss === BOSS;
}

function isIncoming(line) {
  // "hunt debug stance incoming multiplier=1.5" -> kind stays "stance".
  return line.kind === "stance" && line.multiplier !== undefined;
}

function isTransition(event) {
  return (line) => line.kind === "stance" && line.event === event && line.boss === BOSS;
}

function num(line, key) {
  const value = Number(line[key]);
  return Number.isFinite(value) ? value : NaN;
}

function near(actual, expected) {
  return Number.isFinite(actual) && Math.abs(actual - expected) <= 0.01;
}

export async function run(ctx) {
  const hunt = createHunt(ctx);
  let bot1 = null;
  let bot2 = null;
  let difficulty = "";

  async function healBoth() {
    await hunt.rcon("effect give fugubot1 minecraft:instant_health 1 10 true");
    await hunt.rcon("effect give fugubot2 minecraft:instant_health 1 10 true");
  }

  // hunt-obs.tpBoss assumes the overworld 18000 arena; the colosseum world uses
  // its own coordinates, so teleport relative to the boss without the ARENA check.
  async function tpNearBoss(bot, dx, dz) {
    const reply = await hunt.rcon(
      `execute at @e[tag=fugu_hunt_boss,limit=1] run tp ${bot.username} ~${dx} ~ ~${dz}`
    );
    await ctx.sleep(500);
    ctx.note(`${bot.username} tpNear boss reply=${reply}`);
  }

  // Collect every parsed line until pred(all) holds (pred sees the full buffer).
  // Needed when one hit must produce two different lines (gain + incoming).
  async function collectUntil(ms, pred) {
    const all = [];
    const started = Date.now();
    while (Date.now() - started < ms) {
      for (const line of hunt.pull()) {
        all.push(line);
        if (pred(all)) return all;
      }
      await ctx.sleep(50);
    }
    return all;
  }

  // Send one damage hit and wait for its gain line. Retries the send when no
  // gain line shows up (e.g. a transient no-damage window); the caller checks
  // the gauge progression, so a duplicated application fails loudly there.
  async function sendHit(expectHit) {
    for (let attempt = 1; attempt <= 3; attempt += 1) {
      hunt.pull();
      await hunt.rcon(DAMAGE);
      const found = await hunt.until(5_000, (line) => isGain(line));
      if (found[0]) return found[0];
      ctx.note(`hit ${expectHit} attempt ${attempt}: no stance gain log, retrying`);
      await ctx.sleep(150);
    }
    return null;
  }

  function checkNormalGain(line, hit) {
    if (!line) {
      hunt.noteResult("FAIL", "break-start", `hit ${hit}: no stance gain log after 3 attempts`);
    }
    if (line.kind !== "NORMAL" || line.weak !== "false") {
      hunt.noteResult(
        "FAIL",
        "normal-gain",
        `hit ${hit}: kind=${line.kind} weak=${line.weak} raw=${line.raw}`
      );
    }
    if (!near(num(line, "gained"), 2)) {
      hunt.noteResult(
        "FAIL",
        "normal-gain",
        `hit ${hit}: gained=${line.gained} expected 2 (raw=${line.raw})`
      );
    }
    if (!near(num(line, "gauge"), hit * 2)) {
      hunt.noteResult(
        "FAIL",
        "normal-gain",
        `hit ${hit}: gauge=${line.gauge} expected ${hit * 2} (raw=${line.raw})`
      );
    }
    if (line.blocked !== "false") {
      hunt.noteResult("FAIL", "normal-gain", `hit ${hit}: blocked=${line.blocked} raw=${line.raw}`);
    }
  }

  try {
    await ctx.step("join bots", async () => {
      bot1 = await hunt.joinBot("fugubot1");
      bot2 = await hunt.joinBot("fugubot2");
      return "fugubot1 fugubot2";
    }, 180_000);

    await ctx.step("prepare", async () => {
      difficulty = await hunt.rcon("difficulty");
      ctx.note(`difficulty: ${difficulty}`);
      if (/peaceful|ピースフル/i.test(difficulty)) {
        await hunt.rcon("difficulty easy");
      }
      await hunt.rcon("op fugubot1");
      await hunt.rcon("op fugubot2");
      await hunt.rcon("gamemode survival fugubot1");
      await hunt.rcon("gamemode survival fugubot2");
      await hunt.rcon("hunt stop");
      // Use the dedicated colosseum world so both bots are counted as arena
      // participants regardless of the slot's legacy stored arena location.
      const arenaReply = await hunt.rcon("hunt arena colosseum");
      ctx.note(`arena: ${arenaReply}`);
      const join1 = await hunt.chat(
        bot1,
        "/hunt join",
        (text) => text.includes("コロシアム") || text.includes("アリーナ") || text.includes("Hunt"),
        10_000
      );
      const join2 = await hunt.chat(
        bot2,
        "/hunt join",
        (text) => text.includes("コロシアム") || text.includes("アリーナ") || text.includes("Hunt"),
        10_000
      );
      ctx.note(`join: ${join1} / ${join2}`);
      await hunt.rcon("execute in fugu_hunt_arena run kill @e[tag=fugu_hunt_boss]");
      await hunt.rcon("execute in fugu_hunt_arena run kill @e[tag=fugu_hunt_add]");
      await hunt.heal(bot1, false);
      await hunt.heal(bot2, false);
      await hunt.rcon("effect give fugubot1 minecraft:resistance 600 4 true");
      await hunt.rcon("effect give fugubot2 minecraft:resistance 600 4 true");
      await hunt.rcon("effect give fugubot1 minecraft:regeneration 600 2 true");
      await hunt.rcon("effect give fugubot2 minecraft:regeneration 600 2 true");
      await hunt.rcon("hunt stop");
      return "prepared";
    }, 90_000);

    await ctx.step("start nikillum", async () => {
      await hunt.rcon("hunt stop");
      await hunt.rcon("execute in fugu_hunt_arena run kill @e[tag=fugu_hunt_boss]");
      await hunt.rcon("execute in fugu_hunt_arena run kill @e[tag=fugu_hunt_add]");
      const reply = await hunt.rcon("hunt start nikillum");
      if (!reply.includes("開始 encounter=") || !reply.includes("kit=nikillum")) {
        hunt.noteResult("FAIL", "startup", `unexpected start reply: ${reply}`);
      }
      const adds = await hunt.until(20_000, (line) => line.kind === "add");
      if (!adds.length) {
        hunt.noteResult("FAIL", "startup", "no add spawn log after hunt start");
      }
      // fugubot1 (the /damage attacker) stays nearest so the boss faces it:
      // hits then land from the front and cannot pick up the Nikillum beam
      // back-attack x2 deepening.
      await tpNearBoss(bot1, 4, 0);
      await tpNearBoss(bot2, 18, 0);
      await hunt.heal(bot1, false);
      await hunt.heal(bot2, false);
      await hunt.rcon("effect give fugubot1 minecraft:resistance 600 4 true");
      await hunt.rcon("effect give fugubot2 minecraft:resistance 600 4 true");
      await hunt.rcon("effect give fugubot1 minecraft:regeneration 600 2 true");
      await hunt.rcon("effect give fugubot2 minecraft:regeneration 600 2 true");
      hunt.pull(); // discard initial hunt debug logs before the first hit
      hunt.noteResult("PASS", "startup", reply);
      return hunt.summary();
    }, 60_000);

    await ctx.step("first normal hit +2", async () => {
      const line = await sendHit(1);
      checkNormalGain(line, 1);
      if (line.breakStarted !== "false") {
        hunt.noteResult("FAIL", "normal-gain", `hit 1: breakStarted=${line.breakStarted}`);
      }
      hunt.noteResult("PASS", "normal-gain", `gained=${line.gained} gauge=${line.gauge}`);
      // Wait past the hurt invulnerability window before the next /damage hit.
      await ctx.sleep(900);
      return hunt.summary();
    }, 30_000);

    await ctx.step("hits 2-50 reach break at 100", async () => {
      for (let hit = 2; hit <= 50; hit += 1) {
        const line = await sendHit(hit);
        checkNormalGain(line, hit);
        if (hit < 50 && line.breakStarted === "true") {
          hunt.noteResult(
            "FAIL",
            "break-start",
            `hit ${hit}: breakStarted=true before gauge 100 (raw=${line.raw})`
          );
        }
        if (hit === 50 && line.breakStarted !== "true") {
          hunt.noteResult(
            "FAIL",
            "break-start",
            `hit 50: breakStarted=${line.breakStarted} gauge=${line.gauge} raw=${line.raw}`
          );
        }
        if (hit % 8 === 0) {
          await healBoth();
        }
        await ctx.sleep(800);
      }
      hunt.noteResult("PASS", "break-start", "50th hit gauge=100 breakStarted=true, none earlier");
      return hunt.summary();
    }, 180_000);

    await ctx.step("blocked during break + 1.5x incoming", async () => {
      // Must land inside the 3s break window: send right away.
      hunt.pull();
      await hunt.rcon(DAMAGE);
      const lines = await collectUntil(5_000, (all) => {
        const gain = all.find((line) => isGain(line));
        const incoming = all.find((line) => isIncoming(line));
        return gain && incoming;
      });
      const gain = lines.find((line) => isGain(line));
      const incoming = lines.find((line) => isIncoming(line));
      if (!gain) {
        hunt.noteResult("FAIL", "break-blocked", "no gain log for the during-break hit");
      }
      if (
        gain.blocked !== "true" ||
        !near(num(gain, "gained"), 0) ||
        !near(num(gain, "gauge"), 100) ||
        gain.breakStarted !== "false"
      ) {
        hunt.noteResult("FAIL", "break-blocked", `raw=${gain.raw}`);
      }
      hunt.noteResult(
        "PASS",
        "break-blocked",
        `blocked=${gain.blocked} gained=${gain.gained} gauge=${gain.gauge}`
      );
      if (!incoming || !near(Number(incoming.multiplier), 1.5)) {
        hunt.noteResult(
          "FAIL",
          "break-multiplier",
          incoming ? `multiplier=${incoming.multiplier} raw=${incoming.raw}` : "no incoming line"
        );
      }
      hunt.noteResult("PASS", "break-multiplier", `multiplier=${incoming.multiplier}`);
      return hunt.summary();
    }, 30_000);

    await ctx.step("break end", async () => {
      const found = await hunt.until(5_000, isTransition("break_end"));
      if (!found.length) {
        hunt.noteResult("FAIL", "break-end", "no stance event=break_end within 5s of break");
      }
      hunt.noteResult("PASS", "break-end", found[0].raw);
      return hunt.summary();
    }, 30_000);

    await ctx.step("blocked during lock", async () => {
      hunt.pull();
      await hunt.rcon(DAMAGE);
      const found = await hunt.until(5_000, (line) => isGain(line));
      const line = found[0];
      if (!line) {
        hunt.noteResult("FAIL", "lock-blocked", "no gain log for the during-lock hit");
      }
      if (line.blocked !== "true" || !near(num(line, "gained"), 0) || !near(num(line, "gauge"), 0)) {
        hunt.noteResult("FAIL", "lock-blocked", `raw=${line.raw}`);
      }
      hunt.noteResult(
        "PASS",
        "lock-blocked",
        `blocked=${line.blocked} gained=${line.gained} gauge=${line.gauge}`
      );
      return hunt.summary();
    }, 30_000);

    await ctx.step("lock end after 20s", async () => {
      const started = Date.now();
      let found = [];
      while (Date.now() - started < 25_000 && !found.length) {
        found = await hunt.until(2_000, isTransition("lock_end"));
        if (!found.length) await healBoth();
      }
      if (!found.length) {
        hunt.noteResult("FAIL", "lock-end", "no stance event=lock_end within 25s");
      }
      hunt.noteResult("PASS", "lock-end", found[0].raw);
      return hunt.summary();
    }, 60_000);

    await ctx.step("gain resumes after lock", async () => {
      await healBoth();
      const line = await sendHit(1);
      checkNormalGain(line, 1);
      if (line.breakStarted !== "false") {
        hunt.noteResult("FAIL", "lock-resume", `breakStarted=${line.breakStarted} raw=${line.raw}`);
      }
      hunt.noteResult("PASS", "lock-resume", `gained=${line.gained} gauge=${line.gauge}`);
      return hunt.summary();
    }, 30_000);
  } finally {
    try {
      await hunt.rcon("hunt stop");
    } catch (err) {
      ctx.note(`hunt stop: ${err.message}`);
    }
    try {
      await hunt.rcon("execute in fugu_hunt_arena run kill @e[tag=fugu_hunt_boss]");
      await hunt.rcon("execute in fugu_hunt_arena run kill @e[tag=fugu_hunt_add]");
    } catch (err) {
      ctx.note(`kill adds: ${err.message}`);
    }
    for (const name of ["fugubot1", "fugubot2"]) {
      try {
        await hunt.rcon(`deop ${name}`);
      } catch (err) {
        ctx.note(`deop ${name}: ${err.message}`);
      }
    }
    if (/peaceful|ピースフル/i.test(difficulty)) {
      try {
        await hunt.rcon("difficulty peaceful");
      } catch (err) {
        ctx.note(`restore difficulty: ${err.message}`);
      }
    }
    ctx.note(hunt.summary());
  }
}
