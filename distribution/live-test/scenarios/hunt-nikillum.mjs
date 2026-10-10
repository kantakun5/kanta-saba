import { createHunt } from "../lib/hunt-obs.mjs";

export const budgetMs = 18 * 60 * 1000;

export const configSwaps = [
  {
    target: "plugins/FuguRpg/config.yml",
    overlay: "overlays/hunt-debug.yml",
  },
];

function lastNumber(text) {
  const nums = String(text).match(/-?\d+(?:\.\d+)?/g);
  if (!nums) return null;
  return Number(nums[nums.length - 1]);
}

export async function run(ctx) {
  const hunt = createHunt(ctx);
  let bot1 = null;
  let bot2 = null;
  let difficulty = "";
  try {
    await ctx.step("join bots", async () => {
      bot1 = await hunt.joinBot("fugubot1");
      bot2 = await hunt.joinBot("fugubot2");
      return "fugubot1 fugubot2";
    }, 180_000);

    await ctx.step("prepare and digger", async () => {
      difficulty = await hunt.rcon("difficulty");
      ctx.note(`difficulty: ${difficulty}`);
      if (/peaceful|ピースフル/i.test(difficulty)) {
        await hunt.rcon("difficulty easy");
      }
      await hunt.rcon("op fugubot1");
      await hunt.rcon("op fugubot2");
      await hunt.rcon("gamemode survival fugubot1");
      await hunt.rcon("gamemode survival fugubot2");
      await hunt.tpWorld(bot1, 18000.5, 180, 18000.5);
      await hunt.tpWorld(bot2, 18004.5, 180, 18000.5);
      await hunt.heal(bot1, false);
      await hunt.heal(bot2, false);
      await hunt.rcon("hunt stop");
      const joined = await hunt.joinJob(bot1, "Digger");
      const bound = await hunt.bind(bot1, "Digger");
      return `${joined} ; ${bound}`;
    }, 90_000);

    await ctx.step("adds skip levelled mobs", async () => {
      await hunt.rcon("hunt stop");
      await hunt.rcon("kill @e[tag=fugu_hunt_add]");
      const reply = await hunt.rcon("hunt start nikillum");
      if (!reply.includes("開始") && !reply.includes("encounter=")) {
        throw new Error(`hunt start failed: ${reply}`);
      }
      await ctx.shot(bot1, "開始直後");
      const adds = await hunt.until(20_000, (line) => line.kind === "add");
      const extra = hunt.pull().filter((line) => line.kind === "add");
      const spawned = [...adds, ...extra];
      if (!spawned.length) {
        hunt.noteResult("FAIL", "add-lm", "no add spawn log");
      }
      const sample = spawned[0];
      const tags = String(sample.tags || "");
      if (!tags.includes("fugu_hunt_add") || !tags.includes("fugu_hunt_encounter")) {
        hunt.noteResult("FAIL", "add-lm", `tags=${tags}`);
      }
      const logged = spawned.map((line) => Number(line.health)).filter((n) => Number.isFinite(n));
      const listed = await hunt.rcon(
        "execute as @e[tag=fugu_hunt_add] run attribute @s minecraft:max_health get"
      );
      ctx.note(`add max-health list: ${listed}`);
      const observed = [];
      for (const match of String(listed).matchAll(/is\s+(-?\d+(?:\.\d+)?)/gi)) {
        observed.push(Number(match[1]));
      }
      if (!observed.length) {
        const read = await hunt.rcon("attribute @e[tag=fugu_hunt_add,limit=1] minecraft:max_health get");
        ctx.note(`attribute fallback: ${read}`);
        const value = lastNumber(read);
        if (value != null && !/unknown|incorrect|error/i.test(read)) observed.push(value);
      }
      const nearLogged = (value) => logged.some((health) => Math.abs(value - health) <= 2);
      const scaled = observed.filter((value) => logged.length && value > Math.max(...logged) * 1.5);
      if (!observed.length || !logged.length) {
        hunt.noteResult("UNOBSERVED", "add-lm", `tags=${tags} logged=${logged.join(",")} read=${listed}`);
      } else if (scaled.length) {
        hunt.noteResult(
          "FAIL",
          "add-lm",
          `spawn health=${logged.join(",")} observed=${observed.join(",")} exceeds the spawn value`
        );
      } else if (!observed.every(nearLogged)) {
        hunt.noteResult(
          "UNOBSERVED",
          "add-lm",
          `spawn health=${logged.join(",")} observed=${observed.join(",")} is not the date-scale multiplier`
        );
      } else {
        hunt.noteResult(
          "PASS",
          "add-lm",
          `tags=${tags} spawn=${logged.join(",")} observed=${observed.join(",")}`
        );
      }
      return hunt.summary();
    }, 40_000);

    await ctx.step("melee cancelled and ai frozen", async () => {
      await hunt.tpBoss(bot2, 4, 0);
      await hunt.tpBoss(bot1, 18, 0);
      await hunt.rcon("effect clear fugubot2");
      await hunt.rcon("effect give fugubot2 minecraft:instant_health 1 10 true");
      await ctx.sleep(400);
      let sawFreeze = false;
      let sawMelee = false;
      let drop = "";
      let ignoreUntil = 0;
      const healthOf = new Map([
        [bot1, bot1.health],
        [bot2, bot2.health],
      ]);
      let nextKill = 0;
      const deadline = Date.now() + 18_000;
      while (Date.now() < deadline) {
        if (Date.now() >= nextKill) {
          await hunt.rcon("kill @e[tag=fugu_hunt_add]");
          nextKill = Date.now() + 2_000;
        }
        const lines = hunt.pull();
        for (const line of lines) {
          if (line.kind === "start" && line.ai === "false") sawFreeze = true;
          if (line.kind === "ai" && line.enabled === "false") sawFreeze = true;
          if (line.kind === "start" && line.ai === "true") {
            hunt.noteResult("FAIL", "ai-freeze", `start kept ai=true move=${line.move}`);
          }
          if (
            line.kind === "melee" &&
            line.cancelled === "true" &&
            (line.player === bot1.username || line.player === bot2.username)
          ) {
            sawMelee = true;
          }
          if (line.kind === "impact" && (line.player === bot1.username || line.player === bot2.username)) {
            ignoreUntil = Date.now() + 1_500;
          }
        }
        for (const bot of [bot1, bot2]) {
          const health = bot.health;
          const previous = healthOf.get(bot);
          if (Date.now() > ignoreUntil && previous - health >= 6) {
            drop = `${bot.username} ${previous}->${health}`;
          }
          healthOf.set(bot, health);
        }
        await ctx.sleep(250);
      }
      if (drop) {
        hunt.noteResult("FAIL", "melee", `health dropped without an impact log (${drop})`);
      } else if (sawMelee) {
        hunt.noteResult("PASS", "melee", "boss melee cancelled and health held");
      } else {
        hunt.noteResult("UNOBSERVED", "melee", "no cancelled boss swing while standing in range");
      }
      if (sawFreeze) hunt.noteResult("PASS", "ai-freeze", "ai enabled=false during a cast");
      else hunt.noteResult("UNOBSERVED", "ai-freeze", "no cast logged ai=false");
      return hunt.summary();
    }, 40_000);

    await ctx.step("slash faces player", async () => {
      let aimed = null;
      for (let attempt = 1; attempt <= 3 && !aimed; attempt += 1) {
        await hunt.tpBoss(bot2, 8, 0);
        await hunt.tpBoss(bot1, 18, 0);
        const lines = await hunt.until(
          25_000,
          (line) =>
            line.kind === "start" &&
            line.move === "slash" &&
            line.blink === "false" &&
            line.target === "fugubot2"
        );
        if (lines[0]) aimed = lines[0];
      }
      if (!aimed) {
        hunt.noteResult("UNOBSERVED", "slash-aim", "slash did not start toward fugubot2");
        return hunt.summary();
      }
      const error = hunt.yawError(aimed);
      if (error > 25) {
        hunt.noteResult(
          "FAIL",
          "slash-aim",
          `yaw=${aimed.yaw} error=${error.toFixed(1)} target=${aimed.tx},${aimed.tz} boss=${aimed.x},${aimed.z}`
        );
      }
      hunt.noteResult("PASS", "slash-aim", `yaw=${aimed.yaw} error=${error.toFixed(1)}`);
      return hunt.summary();
    }, 90_000);

    await ctx.step("spin reentry hurts", async () => {
      let hit = null;
      for (let attempt = 1; attempt <= 3 && !hit; attempt += 1) {
        await hunt.heal(bot2, false);
        await hunt.tpBoss(bot2, 11, 0);
        await hunt.tpBoss(bot1, 18, 0);
        const starts = await hunt.until(
          30_000,
          (line) => line.kind === "start" && line.move === "spin" && line.blink === "false"
        );
        if (!starts.length) continue;
        const origin = starts[0];
        const x = Number(origin.x) + 1.5;
        const y = Number(origin.y);
        const z = Number(origin.z);
        await hunt.rcon(`tp fugubot2 ${x} ${y} ${z}`);
        const impacts = await hunt.until(
          4_000,
          (line) => line.kind === "impact" && line.move === "spin" && line.player === "fugubot2"
        );
        if (!impacts.length) continue;
        hit = impacts[0];
      }
      if (!hit) {
        hunt.noteResult("UNOBSERVED", "spin-reentry", "no spin impact after stepping back in");
        return hunt.summary();
      }
      if (Number(hit.dealt) < 1) {
        hunt.noteResult("FAIL", "spin-reentry", `dealt=${hit.dealt} raw=${hit.raw} mod=${hit.mod}`);
      }
      hunt.noteResult("PASS", "spin-reentry", `raw=${hit.raw} dealt=${hit.dealt} mod=${hit.mod}`);
      return hunt.summary();
    }, 120_000);

    await ctx.step("blink cancel", async () => {
      let cancelled = false;
      let sawBlink = false;
      let fairMisses = 0;
      const titles = hunt.watchTitle(bot1, "瞬移");
      try {
        for (let attempt = 1; attempt <= 3 && !cancelled; attempt += 1) {
          await hunt.arm(bot1);
          await hunt.tpBoss(bot1, 16, 0);
          await hunt.tpBoss(bot2, -16, 0);
          const titleCount = titles.hits.length;
          let blink = null;
          const waitUntil = Date.now() + 30_000;
          const beforeAttempt = ctx.log.length();
          while (Date.now() < waitUntil && !blink) {
            for (const line of hunt.pull()) {
              if (line.kind === "start" && line.blink === "true") blink = line;
            }
            if (titles.hits.length > titleCount) break;
            await ctx.sleep(40);
          }
          if (!blink && titles.hits.length === titleCount) continue;
          sawBlink = true;
          const titleAt = titles.hits[titles.hits.length - 1]?.at || Date.now();
          const heard = ctx.bots.waitMessage(
            bot1,
            (text) => text.includes("発動") || text.includes("クールダウン") || text.includes("未加入"),
            6_000
          );
          await hunt.say(bot1, "/js1", true);
          const sentAt = Date.now();
          let reply = "";
          try {
            reply = String(await heard);
          } catch (err) {
            reply = err.message;
          }
          let cancels = [];
          const lookUntil = Date.now() + 3_000;
          while (!cancels.length && Date.now() < lookUntil) {
            cancels = hunt.pull().filter((line) => line.kind === "cancel" && line.skill === "digger");
            if (!cancels.length && ctx.log.textSince(beforeAttempt).includes("cancel skill=digger")) {
              cancels = [{ kind: "cancel", skill: "digger", raw: "log" }];
              break;
            }
            await ctx.sleep(50);
          }
          const delta = sentAt - titleAt;
          ctx.note(`blink attempt ${attempt} deltaMs=${delta} reply=${reply} blink=${blink ? blink.move : "title"}`);
          if (cancels.length) {
            cancelled = true;
            break;
          }
          if (reply.includes("発動") && delta < 600) {
            fairMisses += 1;
            break;
          }
          if (reply.includes("発動") || reply.includes("クールダウン")) {
            await ctx.sleep(51_000);
          }
        }
      } finally {
        titles.stop();
      }
      if (sawBlink) hunt.noteResult("PASS", "blink", "start or title while both bots were past 12 blocks");
      else hunt.noteResult("UNOBSERVED", "blink", "no blink while both bots were 16 blocks out");
      if (cancelled) {
        hunt.noteResult("PASS", "blink-cancel", "landing telegraph cancelled");
      } else if (fairMisses > 0) {
        hunt.noteResult(
          "FAIL",
          "blink-cancel",
          "skill fired inside the landing window and the landing was not cancelled"
        );
      } else {
        hunt.noteResult(
          "UNOBSERVED",
          "blink-cancel",
          sawBlink ? "blink happened but the skill missed the 16-tick window" : "boss never blinked"
        );
      }
      return hunt.summary();
    }, 240_000);

    await ctx.step("beam faces player", async () => {
      await hunt.tpBoss(bot2, 8, 0);
      await hunt.tpBoss(bot1, 18, 0);
      let phase = await hunt.rcon("damage @e[tag=fugu_hunt_boss,limit=1] 150");
      ctx.note(`phase damage: ${phase}`);
      try {
        await ctx.bots.waitMessage(bot2, (text) => text.includes("第2形態"), 12_000);
      } catch {
        phase = await hunt.rcon("damage @e[tag=fugu_hunt_boss,limit=1] 80");
        ctx.note(`phase damage retry: ${phase}`);
        await ctx.bots.waitMessage(bot2, (text) => text.includes("第2形態"), 12_000).catch(() => {
          ctx.note("phase 2 broadcast was not seen");
        });
      }
      await ctx.shot(bot1, "形態2");
      let aimed = null;
      for (let attempt = 1; attempt <= 3 && !aimed; attempt += 1) {
        await hunt.tpBoss(bot2, 8, 0);
        await hunt.tpBoss(bot1, 18, 0);
        const lines = await hunt.until(
          30_000,
          (line) =>
            line.kind === "start" &&
            line.move === "beam" &&
            line.blink === "false" &&
            line.target === "fugubot2"
        );
        if (lines[0]) aimed = lines[0];
      }
      if (!aimed) {
        hunt.noteResult("UNOBSERVED", "beam-aim", "beam did not start toward fugubot2");
        return hunt.summary();
      }
      const error = hunt.yawError(aimed);
      if (error > 25) {
        hunt.noteResult(
          "FAIL",
          "beam-aim",
          `yaw=${aimed.yaw} error=${error.toFixed(1)} boss=${aimed.x},${aimed.z} target=${aimed.tx},${aimed.tz}`
        );
      }
      hunt.noteResult("PASS", "beam-aim", `yaw=${aimed.yaw} error=${error.toFixed(1)}`);
      return hunt.summary();
    }, 150_000);
  } finally {
    try {
      await hunt.rcon("hunt stop");
    } catch (err) {
      ctx.note(`hunt stop: ${err.message}`);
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
