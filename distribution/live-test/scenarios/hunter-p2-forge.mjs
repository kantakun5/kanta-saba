// B-121c: skill forge (proofs, upgrade, evolution) + evolved rapid cast.
// Command path uses the held item; the GUI is for user visual checks.

const BOT = "fugubot1";

async function rcon(ctx, command) {
  return String(await ctx.rcon.command(command));
}

async function chat(ctx, bot, command, predicate, timeoutMs = 12_000) {
  const heard = ctx.bots.waitMessage(bot, predicate, timeoutMs);
  bot.chat(command);
  return heard;
}

function number(reply) {
  const match = /:\s*(-?[0-9]+(?:\.[0-9]+)?)f?/.exec(String(reply ?? ""));
  return match ? Number(match[1]) : NaN;
}

async function health(ctx, tag) {
  return number(
    await rcon(
      ctx,
      `execute at ${BOT} run data get entity @e[tag=${tag},limit=1] Health`
    )
  );
}

async function status(ctx, bot) {
  const line = await chat(
    ctx,
    bot,
    "/skillforge status",
    (text) => text.includes("held=")
  );
  const out = {};
  for (const part of line.split(/\s+/)) {
    const [key, value] = part.split("=");
    if (key && value !== undefined) out[key] = value;
  }
  return out;
}

export async function run(ctx) {
  let bot = null;
  let opped = false;
  try {
    await ctx.step(
      "join bot",
      async () => {
        bot = await ctx.bots.join(BOT, 90_000);
        return `${BOT} joined`;
      },
      120_000
    );

    await ctx.step(
      "prepare hunter",
      async () => {
        opped = true;
        await rcon(ctx, `op ${BOT}`);
        await rcon(ctx, `gamemode survival ${BOT}`);
        await rcon(ctx, `clear ${BOT}`);
        await rcon(ctx, `effect clear ${BOT}`);
        await rcon(ctx, `effect give ${BOT} resistance 300 4 true`);
        const message = await chat(
          ctx,
          bot,
          "/class hunter",
          (text) => text.includes("戦闘ジョブ") || text.includes("ハンター")
        );
        const proofMessage = await chat(
          ctx,
          bot,
          "/elite proofs 0",
          (text) => text.includes("狩人の証")
        );
        await rcon(ctx, `clear ${BOT}`);
        return `${message} / ${proofMessage}`;
      },
      60_000
    );

    await ctx.step(
      "give target and fodders",
      async () => {
        for (const gift of [
          "hunter_rapid 1 rare nostats",
          "hunter_rapid 1 legendary nostats",
          "hunter_rapid 1 legendary nostats",
          "hunter_rapid 1 legendary nostats",
        ]) {
          const reply = await chat(
            ctx,
            bot,
            `/elite give ${gift}`,
            (text) => text.includes("付与") || text.includes("失敗")
          );
          if (!reply.includes("付与")) throw new Error(`give ${gift}: ${reply}`);
          await ctx.sleep(900);
        }
        bot.setQuickBarSlot(0);
        await ctx.sleep(300);
        const target = await status(ctx, bot);
        if (target.level !== "1" || target.rarity !== "rare") {
          throw new Error(`target not rare Lv1: ${JSON.stringify(target)}`);
        }
        return `target=${target.rarity}/${target.level} unique=${target.unique}`;
      },
      60_000
    );

    await ctx.step(
      "dismantle three legendaries",
      async () => {
        let proofs = 0;
        for (const slot of [1, 2, 3]) {
          bot.setQuickBarSlot(slot);
          await ctx.sleep(250);
          const state = await status(ctx, bot);
          if (state.rarity !== "legendary") {
            throw new Error(`fodder slot ${slot} is not legendary: ${JSON.stringify(state)}`);
          }
          const reply = await chat(
            ctx,
            bot,
            "/skillforge dismantle",
            (text) => text.includes("分解") || text.includes("ありません")
          );
          if (!reply.includes("分解")) throw new Error(`dismantle slot ${slot}: ${reply}`);
          const match = /所持\s+(\d+)/.exec(reply);
          if (match) proofs = Number(match[1]);
          await ctx.sleep(700);
        }
        if (proofs !== 12) throw new Error(`expected 12 proofs, got ${proofs}`);
        return `proofs=${proofs}`;
      },
      60_000
    );

    await ctx.step(
      "upgrade to level five",
      async () => {
        bot.setQuickBarSlot(0);
        await ctx.sleep(250);
        for (let i = 0; i < 4; i++) {
          const reply = await chat(
            ctx,
            bot,
            "/skillforge upgrade",
            (text) => text.includes("強化") || text.includes("足りません")
          );
          if (!reply.includes("強化")) throw new Error(`upgrade ${i}: ${reply}`);
          await ctx.sleep(700);
        }
        const state = await status(ctx, bot);
        if (state.level !== "5") throw new Error(`not Lv5: ${JSON.stringify(state)}`);
        if (state.rarity !== "rare" || state.unique !== "1") {
          throw new Error(`rarity/unique lost: ${JSON.stringify(state)}`);
        }
        if (state.evolved !== "false") throw new Error(`already evolved: ${JSON.stringify(state)}`);
        if (state.proofs !== "5") throw new Error(`proofs after upgrade: ${JSON.stringify(state)}`);
        return `level=5 rarity=${state.rarity} unique=${state.unique} proofs=${state.proofs}`;
      },
      60_000
    );

    await ctx.step(
      "evolve rapid",
      async () => {
        const reply = await chat(
          ctx,
          bot,
          "/skillforge evolve",
          (text) => text.includes("進化") || text.includes("足りません")
        );
        if (!reply.includes("進化")) throw new Error(`evolve: ${reply}`);
        const state = await status(ctx, bot);
        if (state.evolved !== "true" || state.name !== "連弩") {
          throw new Error(`evolve state: ${JSON.stringify(state)}`);
        }
        if (state.proofs !== "1") throw new Error(`proofs after evolve: ${JSON.stringify(state)}`);
        return `name=${state.name} evolved=${state.evolved} proofs=${state.proofs}`;
      },
      30_000
    );

    await ctx.step(
      "evolved rapid hits five times",
      async () => {
        await rcon(ctx, `give ${BOT} minecraft:crossbow`);
        await rcon(ctx, `execute at ${BOT} run kill @e[type=!player,distance=..20]`);
        await rcon(ctx, `forceload add 9990 9990 10010 10010`);
        await rcon(ctx, `fill 9990 149 9990 10010 149 10010 minecraft:stone`);
        await rcon(ctx, `tp ${BOT} 10000.5 150 10000.5 0 0`);
        await rcon(
          ctx,
          `summon minecraft:ravager 10000.5 150 10003.5 {NoAI:1b,Silent:1b,PersistenceRequired:1b,Tags:["fugu_forge_mob"]}`
        );
        await rcon(
          ctx,
          `execute at ${BOT} run data merge entity @e[tag=fugu_forge_mob,limit=1] {Health:100f}`
        );
        await ctx.sleep(400);
        const before = await health(ctx, "fugu_forge_mob");
        bot.setQuickBarSlot(0);
        await ctx.sleep(250);
        bot.chat("/fuguskill 1");
        await ctx.sleep(1_600);
        const after = await health(ctx, "fugu_forge_mob");
        if (!Number.isFinite(before) || !Number.isFinite(after)) {
          throw new Error(`rapid health parse ${before}/${after}`);
        }
        if (before - after < 30.0) {
          throw new Error(`evolved rapid did not hit five times: ${before} -> ${after}`);
        }
        await rcon(ctx, `execute at ${BOT} run kill @e[tag=fugu_forge_mob]`);
        return `rapid ${before.toFixed(1)} -> ${after.toFixed(1)}`;
      },
      60_000
    );

    await ctx.step(
      "cleanup",
      async () => {
        await rcon(ctx, `execute at ${BOT} run kill @e[type=!player,distance=..30]`);
        await rcon(ctx, `deop ${BOT}`);
        opped = false;
        return "cleaned";
      },
      30_000
    );
  } finally {
    if (opped) {
      try {
        await rcon(ctx, `deop ${BOT}`);
      } catch {
        // harness cleanup also deops
      }
    }
  }
}
