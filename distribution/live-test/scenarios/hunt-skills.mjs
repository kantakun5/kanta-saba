import { createHunt } from "../lib/hunt-obs.mjs";

export const budgetMs = 16 * 60 * 1000;

export const configSwaps = [
  {
    target: "plugins/FuguRpg/config.yml",
    overlay: "overlays/hunt-debug.yml",
  },
];

const ARTS = new Set(["rupture", "spikes", "scream", "feast"]);
const NEAREST_GAP = 1;

function botXz(bot) {
  const pos = bot.entity && bot.entity.position;
  if (!pos) return null;
  return { x: pos.x, z: pos.z };
}

function horiz(ax, az, bx, bz) {
  return Math.hypot(ax - bx, az - bz);
}

/** Who is nearer to the boss on this start line. Target uses the log coords from cast time. */
function castLayout(line, bots) {
  const bx = Number(line.x);
  const bz = Number(line.z);
  const tx = Number(line.tx);
  const tz = Number(line.tz);
  if (![bx, bz, tx, tz].every((n) => Number.isFinite(n))) return null;
  const rows = [];
  for (const bot of bots) {
    const live = botXz(bot);
    if (!live) return null;
    const targeted = bot.username === line.target;
    const x = targeted ? tx : live.x;
    const z = targeted ? tz : live.z;
    rows.push({
      name: bot.username,
      d: horiz(bx, bz, x, z),
      source: targeted ? "log" : "bot",
    });
  }
  rows.sort((a, b) => a.d - b.d);
  const gap = rows.length > 1 ? rows[1].d - rows[0].d : 0;
  return {
    rows,
    nearest: gap < NEAREST_GAP ? null : rows[0].name,
    text: rows.map((row) => `${row.name}=${row.d.toFixed(1)}(${row.source})`).join(" "),
  };
}

function artStart(line) {
  return (
    line.kind === "start" &&
    line.kit === "chogath" &&
    (line.move === "rupture" || line.move === "spikes")
  );
}

export async function run(ctx) {
  const hunt = createHunt(ctx);
  let bot1 = null;
  let bot2 = null;
  let difficulty = "";
  const reward = { at: 0 };
  const onReward = (bot) => (message) => {
    const text = String(message ?? "").replace(/§./g, "");
    if (text.includes("撃破！報酬") && !reward.at) {
      reward.at = Date.now();
      reward.bot = bot.username;
      reward.text = text;
    }
  };
  let off1 = null;
  let off2 = null;
  try {
    await ctx.step("join bots", async () => {
      bot1 = await hunt.joinBot("fugubot1");
      bot2 = await hunt.joinBot("fugubot2");
      off1 = onReward(bot1);
      off2 = onReward(bot2);
      bot1.on("messagestr", off1);
      bot2.on("messagestr", off2);
      return "fugubot1 fugubot2";
    }, 180_000);

    await ctx.step("prepare and jobs", async () => {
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
      const joined = await Promise.all([
        hunt.joinJob(bot1, "Hunter"),
        hunt.joinJob(bot2, "Crafter"),
      ]);
      const brewer = await hunt.joinJob(bot2, "Brewer");
      const bound = await Promise.all([hunt.bind(bot1, "Hunter"), hunt.bind(bot2, "Crafter")]);
      return `${joined.join(" | ")} ; ${brewer} ; ${bound.join(" | ")}`;
    }, 120_000);

    await ctx.step("start chogath", async () => {
      const reply = await hunt.rcon("hunt start chogath");
      if (!reply.includes("開始") && !reply.includes("encounter=")) {
        throw new Error(`hunt start failed: ${reply}`);
      }
      const adds = await hunt.until(20_000, (line) => line.kind === "add");
      if (!adds.length) throw new Error("no add spawn log");
      await hunt.tpBoss(bot2, 4, 0);
      await hunt.tpBoss(bot1, 10, 0);
      await ctx.shot(bot1, "開始直後");
      return reply;
    }, 40_000);

    async function placeNearBoss(bot, dx, dz) {
      const reply = await hunt.rcon(
        `execute at @e[tag=fugu_hunt_boss,limit=1] run tp ${bot.username} ~${dx} ~ ~${dz}`
      );
      if (/no entity|Could not|Incorrect|Unknown|いません|見つかりません/i.test(reply)) {
        throw new Error(`tp at boss failed: ${reply}`);
      }
      const nums = String(reply).match(/-?\d+(?:\.\d+)?/g);
      const dest =
        nums && nums.length >= 3
          ? { x: Number(nums[nums.length - 3]), z: Number(nums[nums.length - 1]) }
          : null;
      const deadline = Date.now() + 3_000;
      while (Date.now() < deadline) {
        const pos = botXz(bot);
        if (pos && dest && horiz(pos.x, pos.z, dest.x, dest.z) < 1.5) return pos;
        await ctx.sleep(100);
      }
      return botXz(bot);
    }

    await ctx.step("bait control then bait", async () => {
      let control = null;
      for (let attempt = 1; attempt <= 3 && !control; attempt += 1) {
        await placeNearBoss(bot2, 4, 0);
        await placeNearBoss(bot1, 10, 0);
        hunt.pull();
        const deadline = Date.now() + 8_000;
        while (Date.now() < deadline && !control) {
          for (const line of hunt.pull().filter(artStart)) {
            const layout = castLayout(line, [bot1, bot2]);
            ctx.note(
              `bait-control sample attempt=${attempt} move=${line.move} target=${line.target} ${layout ? layout.text : "no position"}`
            );
            if (!layout || !layout.nearest) continue;
            if (line.target === layout.nearest) {
              control = { line, layout };
              break;
            }
            hunt.noteResult(
              "FAIL",
              "bait-control",
              `target=${line.target} nearest=${layout.nearest} move=${line.move} ${layout.text}`
            );
          }
          if (!control) await ctx.sleep(200);
        }
      }
      if (!control) {
        hunt.noteResult("UNOBSERVED", "bait-control", "no rupture/spikes with a clear nearest bot");
      } else {
        hunt.noteResult(
          "PASS",
          "bait-control",
          `move=${control.line.move} target=${control.line.target} nearest=${control.layout.nearest} ${control.layout.text}`
        );
      }

      let bait = null;
      for (let attempt = 1; attempt <= 3 && !bait; attempt += 1) {
        await placeNearBoss(bot2, 4, 0);
        await placeNearBoss(bot1, 10, 0);
        await hunt.heal(bot1, false);
        const reply = await hunt.chat(
          bot1,
          "/js1",
          (text) => text.includes("発動") || text.includes("クールダウン") || text.includes("未加入"),
          8_000
        );
        if (!String(reply).includes("発動")) {
          ctx.note(`bait attempt ${attempt} skill: ${reply}`);
          if (String(reply).includes("クールダウン")) continue;
          throw new Error(`hunter skill failed: ${reply}`);
        }
        await placeNearBoss(bot2, 4, 0);
        await placeNearBoss(bot1, 10, 0);
        hunt.pull();
        const deadline = Date.now() + 7_500;
        while (Date.now() < deadline && !bait) {
          for (const line of hunt.pull().filter(artStart)) {
            const layout = castLayout(line, [bot1, bot2]);
            ctx.note(
              `bait sample attempt=${attempt} move=${line.move} target=${line.target} ${layout ? layout.text : "no position"}`
            );
            if (!layout || !layout.nearest) {
              ctx.note(`bait attempt ${attempt} inconclusive; no clear nearest`);
              continue;
            }
            if (line.target === "fugubot1" && layout.nearest === "fugubot1") {
              ctx.note(`bait attempt ${attempt} inconclusive; hunter was also nearest`);
              continue;
            }
            if (line.target === "fugubot1") {
              bait = { line, layout };
              break;
            }
            hunt.noteResult(
              "FAIL",
              "bait",
              `target=${line.target} nearest=${layout.nearest} move=${line.move} ${layout.text}`
            );
          }
          if (!bait) await ctx.sleep(200);
        }
        if (!bait) await ctx.sleep(12_000);
      }
      if (!bait) {
        hunt.noteResult("UNOBSERVED", "bait", "hunter was not targeted while farther than the other bot");
      } else {
        hunt.noteResult(
          "PASS",
          "bait",
          `move=${bait.line.move} target=${bait.line.target} nearest=${bait.layout.nearest} ${bait.layout.text}`
        );
      }
      await ctx.sleep(9_000);
      return hunt.summary();
    }, 210_000);

    await ctx.step("clutch same art", async () => {
      await hunt.tpBoss(bot2, 4, 0);
      await hunt.tpBoss(bot1, 14, 0);
      await hunt.heal(bot2, false);
      const plain = new Map();
      let clutch = null;
      let armed = false;
      const started = Date.now();
      while (Date.now() - started < 120_000 && !clutch) {
        await hunt.tpBoss(bot2, 4, 0);
        await hunt.heal(bot2, false);
        const lines = await hunt.until(
          20_000,
          (line) => line.kind === "impact" && line.player === "fugubot2" && ARTS.has(line.move)
        );
        let judged = false;
        for (const line of lines) {
          if (!armed && line.mod === "none" && hunt.near(line.dealt, line.raw)) {
            plain.set(line.move, line);
          }
          if (!armed || judged) continue;
          judged = true;
          if (line.mod === "clutch") clutch = line;
          else {
            hunt.noteResult(
              "FAIL",
              "clutch-on",
              `expected clutch on next hit, got mod=${line.mod} move=${line.move} raw=${line.raw} dealt=${line.dealt}`
            );
          }
        }
        if (!armed && plain.size > 0) {
          await hunt.arm(bot2);
          hunt.pull();
          const heard = ctx.bots.waitMessage(
            bot2,
            (text) => text.includes("発動") || text.includes("クールダウン"),
            8_000
          );
          await hunt.say(bot2, "/js1", true);
          const reply = await heard;
          if (!String(reply).includes("発動")) {
            ctx.note(`clutch skill: ${reply}`);
            continue;
          }
          armed = true;
        }
        if (!clutch) continue;
        const baseline = plain.get(clutch.move);
        if (!baseline) {
          ctx.note(
            `clutch move=${clutch.move} raw=${clutch.raw} dealt=${clutch.dealt} had no plain sample of that art`
          );
          clutch = null;
          armed = false;
        }
      }
      if (!clutch) {
        hunt.noteResult("UNOBSERVED", "clutch-off", `plain=${[...plain.keys()].join(",") || "none"}`);
        hunt.noteResult("UNOBSERVED", "clutch-on", "no clutch impact");
        return hunt.summary();
      }
      const baseline = plain.get(clutch.move);
      if (!baseline) {
        hunt.noteResult(
          "UNOBSERVED",
          "clutch-off",
          `clutch move=${clutch.move} had no unbuffed sample of the same art`
        );
        hunt.noteResult(
          "UNOBSERVED",
          "clutch-on",
          `move=${clutch.move} raw=${clutch.raw} dealt=${clutch.dealt} without a matching plain hit`
        );
        return hunt.summary();
      }
      if (!hunt.near(baseline.dealt, baseline.raw)) {
        hunt.noteResult(
          "FAIL",
          "clutch-off",
          `move=${baseline.move} raw=${baseline.raw} dealt=${baseline.dealt} mod=${baseline.mod}`
        );
      }
      hunt.noteResult(
        "PASS",
        "clutch-off",
        `move=${baseline.move} raw=${baseline.raw} dealt=${baseline.dealt} mod=${baseline.mod}`
      );
      const expected = Number(clutch.raw) * 0.35;
      if (clutch.mod !== "clutch" || !hunt.near(clutch.dealt, expected)) {
        hunt.noteResult(
          "FAIL",
          "clutch-on",
          `move=${clutch.move} raw=${clutch.raw} dealt=${clutch.dealt} mod=${clutch.mod} expected~${expected}`
        );
      }
      hunt.noteResult(
        "PASS",
        "clutch-on",
        `move=${clutch.move} raw=${clutch.raw} dealt=${clutch.dealt} mod=${clutch.mod}`
      );
      return hunt.summary();
    }, 180_000);

    await ctx.step("scream cleanse", async () => {
      await hunt.bind(bot2, "Brewer");
      let phase = await hunt.rcon("damage @e[tag=fugu_hunt_boss,limit=1] 150");
      ctx.note(`phase damage: ${phase}`);
      let phaseSeen = false;
      try {
        await ctx.bots.waitMessage(bot2, (text) => text.includes("第2形態"), 12_000);
        phaseSeen = true;
      } catch {
        phaseSeen = ctx.log.textSince(0).includes("第2形態");
      }
      if (!phaseSeen) {
        phase = await hunt.rcon("damage @e[tag=fugu_hunt_boss,limit=1] 80");
        ctx.note(`phase damage retry: ${phase}`);
        await ctx.bots.waitMessage(bot2, (text) => text.includes("第2形態"), 12_000).catch(() => {
          ctx.note("phase 2 broadcast was not seen");
        });
      }
      await ctx.shot(bot1, "形態2");
      const giveSlow = await hunt.rcon("effect give fugubot2 minecraft:slowness 2 0 true");
      const giveWeak = await hunt.rcon("effect give fugubot2 minecraft:weakness 2 0 true");
      ctx.note(`effect give: ${giveSlow} | ${giveWeak}`);
      const probe = await hunt.serverDebuffs("fugubot2");
      ctx.note(`effect probe slowness=${probe.slowness} weakness=${probe.weakness} ${probe.reply}`);
      await hunt.rcon("effect clear fugubot2");
      if (!probe.slowness || !probe.weakness) {
        hunt.noteResult(
          "UNOBSERVED",
          "scream-cleanse",
          "server effect read could not see a probe slowness+weakness"
        );
        return hunt.summary();
      }
      let cleansed = false;
      for (let attempt = 1; attempt <= 3 && !cleansed; attempt += 1) {
        await hunt.arm(bot2);
        await hunt.rcon("effect clear fugubot2");
        await hunt.rcon("effect give fugubot2 minecraft:instant_health 1 10 true");
        await hunt.tpBoss(bot2, 8, 0);
        await hunt.tpBoss(bot1, 0, 10);
        const seen = hunt.watchEffects(bot2);
        const lines = await hunt.until(
          40_000,
          (line) => line.kind === "impact" && line.move === "scream" && line.player === "fugubot2"
        );
        if (!lines.length) {
          seen.stop();
          continue;
        }
        let debuff = null;
        const lookUntil = Date.now() + 1_500;
        while (Date.now() < lookUntil) {
          debuff = await hunt.serverDebuffs("fugubot2");
          if (debuff.slowness && debuff.weakness) break;
          await ctx.sleep(100);
        }
        seen.stop();
        if (!debuff || debuff.unreadable || !debuff.slowness || !debuff.weakness) {
          ctx.note(
            `scream attempt ${attempt} impact without both debuffs server=${debuff ? debuff.reply : "none"} client=${JSON.stringify(hunt.effects(bot2))} packets=${JSON.stringify(seen.ids)}`
          );
          continue;
        }
        const heard = ctx.bots.waitMessage(
          bot2,
          (text) => text.includes("発動") || text.includes("クールダウン") || text.includes("解毒"),
          6_000
        );
        await hunt.say(bot2, "/js1", true);
        const reply = await heard;
        if (!String(reply).includes("発動") && !String(reply).includes("解毒")) {
          ctx.note(`scream attempt ${attempt} skill: ${reply}`);
          continue;
        }
        let cleared = false;
        let last = debuff;
        const clearUntil = Date.now() + 2_000;
        while (Date.now() < clearUntil) {
          last = await hunt.serverDebuffs("fugubot2");
          if (!last.unreadable && !last.slowness && !last.weakness) {
            cleared = true;
            break;
          }
          await ctx.sleep(100);
        }
        if (!cleared) {
          hunt.noteResult(
            "FAIL",
            "scream-cleanse",
            `debuff remained after brewer skill server=${last.reply} reply=${reply}`
          );
        }
        cleansed = true;
        hunt.noteResult("PASS", "scream-cleanse", `reply=${reply} server=${last.reply}`);
      }
      if (!cleansed) {
        hunt.noteResult("UNOBSERVED", "scream-cleanse", "scream did not land slowness+weakness on fugubot2");
      }
      return hunt.summary();
    }, 240_000);

    await ctx.step("death before reward", async () => {
      reward.at = 0;
      const before = ctx.log.length();
      const killed = await hunt.rcon("damage @e[tag=fugu_hunt_boss,limit=1] 5000");
      ctx.note(`kill: ${killed}`);
      let deathSeen = 0;
      const deadline = Date.now() + 20_000;
      while (Date.now() < deadline && !deathSeen) {
        const text = ctx.log.textSince(before);
        if (text.includes("hunt death clip chogath")) deathSeen = Date.now();
        await ctx.sleep(50);
      }
      if (!deathSeen) {
        hunt.noteResult("FAIL", "death-order", `death clip missing after: ${killed}`);
      }
      const rewardDeadline = Date.now() + 12_000;
      while (Date.now() < rewardDeadline && !reward.at) {
        await ctx.sleep(50);
      }
      await ctx.shot(bot1, "撃破");
      const text = ctx.log.textSince(before);
      const deathIdx = text.indexOf("hunt death clip chogath");
      const rewardIdx = text.indexOf("撃破！報酬");
      if (deathIdx >= 0 && rewardIdx >= 0) {
        if (deathIdx > rewardIdx) {
          hunt.noteResult("FAIL", "death-order", "reward broadcast is ahead of hunt death clip in the log");
        }
        hunt.noteResult("PASS", "death-order", "log order death clip then 撃破！報酬");
        return hunt.summary();
      }
      if (!reward.at) {
        hunt.noteResult("FAIL", "death-order", "death clip seen but reward broadcast was not");
      }
      if (reward.at + 1000 < deathSeen) {
        hunt.noteResult(
          "FAIL",
          "death-order",
          `reward chat at ${reward.at} before death log observed at ${deathSeen}`
        );
      }
      hunt.noteResult("PASS", "death-order", `death log then chat ${reward.text}`);
      return hunt.summary();
    }, 40_000);
  } finally {
    if (bot1 && off1) bot1.removeListener("messagestr", off1);
    if (bot2 && off2) bot2.removeListener("messagestr", off2);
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
