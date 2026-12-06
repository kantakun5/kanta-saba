// B-133 RAID SAFETY GATE: admin-only raid, participant-safe regeneration.
// Requires a disposable server where plugins/FuguRaid/config.yml already exists
// (raid-default-off creates it on the first boot). This run temporarily sets
// raid.enabled: true and the harness restores the file afterwards.
// Checks: non-op denied, OP generates, vanilla dungeon loot kept, rebuild and
// seed join refused while a player is inside, leave works, empty rebuild works.

const BOT = "fugubot1";
const SEED = 12345;

export const budgetMs = 480_000;

export const configSwaps = [
  { target: "plugins/FuguRaid/config.yml", overlay: "overlays/raid-enabled.yml" },
];

async function rcon(ctx, command) {
  return String(await ctx.rcon.command(command));
}

async function chat(ctx, bot, command, predicate, timeoutMs = 20_000) {
  const heard = ctx.bots.waitMessage(bot, predicate, timeoutMs);
  bot.chat(command);
  return heard;
}

function field(line, key) {
  const match = new RegExp(`${key}=([^\\s]+)`).exec(String(line ?? ""));
  return match ? match[1] : null;
}

function plain(text) {
  return String(text ?? "").replace(/§./g, "").trim();
}

function distance(a, b) {
  return Math.hypot(a.x - b.x, a.y - b.y, a.z - b.z);
}

async function status(ctx, bot) {
  return plain(
    await chat(ctx, bot, "/raid status", (text) => plain(text).includes("modules="))
  );
}

async function mapLines(ctx, bot, timeoutMs = 3_000) {
  const lines = [];
  const listener = (text) => {
    const clean = plain(text);
    if (
      clean.includes("seed=") ||
      clean.includes("cell=") ||
      clean.includes("chest=")
    ) {
      lines.push(clean);
    }
  };
  bot.on("messagestr", listener);
  bot.chat("/raid map");
  await ctx.sleep(timeoutMs);
  bot.removeListener("messagestr", listener);
  return lines;
}

async function openChestItemCount(bot, x, y, z) {
  const Vec3 = bot.entity.position.constructor;
  const block = bot.blockAt(new Vec3(x, y, z));
  if (!block) throw new Error("chest block not loaded");
  const chest = await bot.openContainer(block);
  try {
    return chest.containerItems().length;
  } finally {
    await chest.close().catch(() => {});
  }
}

export async function run(ctx) {
  let bot = null;
  let opped = false;
  let start = null;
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
      "non-op test is denied and does not generate",
      async () => {
        await rcon(ctx, `deop ${BOT}`).catch(() => "(already deopped)");
        await ctx.sleep(500);
        const before = ctx.log.length();
        const reply = plain(
          await chat(
            ctx,
            bot,
            `/raid test ${SEED}`,
            (text) => /管理者|permission|権限/i.test(plain(text)),
            15_000
          )
        );
        await ctx.sleep(1_000);
        if (!/管理者|permission|権限/i.test(reply)) {
          throw new Error(`non-op reply: ${reply}`);
        }
        const window = ctx.log.textSince(before);
        if (/Raid world created|Raid P1 rebuilt/.test(window)) {
          throw new Error("non-op command generated the raid world");
        }
        return reply;
      },
      60_000
    );

    await ctx.step(
      "admin sees no layout before generating",
      async () => {
        opped = true;
        await rcon(ctx, `op ${BOT}`);
        await rcon(ctx, `gamemode survival ${BOT}`);
        await rcon(ctx, `effect clear ${BOT}`);
        await rcon(ctx, `effect give ${BOT} resistance 600 4 true`);
        await ctx.sleep(1_000);
        start = bot.entity.position.clone();
        const state = await status(ctx, bot);
        if (field(state, "built") !== "false") {
          throw new Error(`built before test: ${state}`);
        }
        return state;
      },
      45_000
    );

    await ctx.step(
      "op test generates the layout",
      async () => {
        const reply = plain(
          await chat(
            ctx,
            bot,
            `/raid test ${SEED}`,
            (text) => plain(text).includes("レイドP1"),
            30_000
          )
        );
        await ctx.sleep(1_500);
        if (!reply.includes("レイドP1")) {
          throw new Error(`raid test: ${reply}`);
        }
        const state = await status(ctx, bot);
        if (field(state, "modules") !== "12") throw new Error(`modules: ${state}`);
        if (field(state, "seed") !== String(SEED)) throw new Error(`seed: ${state}`);
        if (Number(field(state, "chests")) < 1) throw new Error(`chests: ${state}`);
        if (field(state, "players") !== "1") throw new Error(`players: ${state}`);
        return state;
      },
      90_000
    );

    await ctx.step(
      "chest keeps vanilla dungeon loot",
      async () => {
        const lines = await mapLines(ctx, bot);
        const chestLine = lines.find((line) => line.includes("chest="));
        if (!chestLine) throw new Error(`no chest in map (${lines.length} lines)`);
        const [cx, cy, cz] = field(chestLine, "chest").split(",").map(Number);
        if (![cx, cy, cz].every(Number.isFinite)) {
          throw new Error(`bad chest line: ${chestLine}`);
        }
        await rcon(
          ctx,
          `execute as ${BOT} at @s run tp @s ${cx + 0.5} ${cy} ${cz + 2.5} 180 20`
        );
        await ctx.sleep(800);
        const data = await rcon(
          ctx,
          `execute as ${BOT} at @s run data get block ${cx} ${cy} ${cz} LootTable`
        );
        if (!/simple_dungeon/.test(data)) {
          throw new Error(`chest loot table: ${data}`);
        }
        await ctx.shot(bot, "loot-chest");

        let opened = "not-opened";
        let openError = null;
        for (let attempt = 1; attempt <= 3; attempt += 1) {
          try {
            const count = await openChestItemCount(bot, cx, cy, cz);
            if (count <= 0) throw new Error(`opened but empty (items=${count})`);
            opened = `items=${count}`;
            openError = null;
            break;
          } catch (err) {
            openError = err;
            await ctx.sleep(1_200);
          }
        }
        if (openError) {
          if (/opened but empty/.test(openError.message)) throw openError;
          ctx.note(`chest open best-effort failed: ${openError.message}`);
          opened = `open-error: ${openError.message}`;
        }
        await ctx.sleep(500);
        return `chest=${cx},${cy},${cz} loot_table=simple_dungeon ${opened}`;
      },
      90_000
    );

    await ctx.step(
      "rebuild and seed join refused while a player is inside",
      async () => {
        const attempts = ["/raid rebuild 999", "/raid rebuild 998", "/raid test 777"];
        for (const command of attempts) {
          const reply = plain(
            await chat(
              ctx,
              bot,
              command,
              (text) => plain(text).includes("再生成できません"),
              15_000
            )
          );
          if (!reply.includes("再生成できません")) {
            throw new Error(`${command}: ${reply}`);
          }
          await ctx.sleep(2_000);
        }
        const stateAfter = await status(ctx, bot);
        if (field(stateAfter, "seed") !== String(SEED)) {
          throw new Error(`seed changed while occupied: ${stateAfter}`);
        }
        if (field(stateAfter, "modules") !== "12") {
          throw new Error(`modules changed while occupied: ${stateAfter}`);
        }
        if (Number(field(stateAfter, "chests")) < 1) {
          throw new Error(`chests disappeared: ${stateAfter}`);
        }
        if (field(stateAfter, "players") !== "1") {
          throw new Error(`players changed: ${stateAfter}`);
        }
        return `seed=${field(stateAfter, "seed")} unchanged after ${attempts.length} attempts`;
      },
      90_000
    );

    await ctx.step(
      "leave returns to the original position",
      async () => {
        const reply = plain(
          await chat(
            ctx,
            bot,
            "/raid leave",
            (text) => plain(text).includes("戻り"),
            15_000
          )
        );
        await ctx.sleep(1_200);
        if (!reply.includes("戻り")) throw new Error(`leave: ${reply}`);
        if (!start) throw new Error("missing start position");
        const moved = distance(bot.entity.position, start);
        if (moved > 8) throw new Error(`did not return: ${moved.toFixed(1)}`);
        return `return distance=${moved.toFixed(1)}`;
      },
      45_000
    );

    await ctx.step(
      "empty raid rebuild succeeds and is measured",
      async () => {
        const tpsBefore = plain(await rcon(ctx, "tps"));
        const startedAt = Date.now();
        const reply = plain(
          await chat(
            ctx,
            bot,
            "/raid rebuild 888",
            (text) =>
              plain(text).includes("再生成しました") ||
              plain(text).includes("再生成できません"),
            60_000
          )
        );
        const elapsedMs = Date.now() - startedAt;
        if (!reply.includes("再生成しました")) {
          throw new Error(`empty rebuild: ${reply}`);
        }
        await ctx.sleep(1_000);
        const state = await status(ctx, bot);
        if (field(state, "seed") !== "888") throw new Error(`seed: ${state}`);
        if (field(state, "modules") !== "12") throw new Error(`modules: ${state}`);
        if (Number(field(state, "chests")) < 1) throw new Error(`chests: ${state}`);
        if (field(state, "players") !== "0") throw new Error(`players: ${state}`);
        const tpsAfter = plain(await rcon(ctx, "tps"));
        ctx.note(`clearArea/rebuild elapsedMs=${elapsedMs}`);
        ctx.note(`tps before: ${tpsBefore}`);
        ctx.note(`tps after: ${tpsAfter}`);
        return `seed=888 rebuildMs=${elapsedMs}`;
      },
      120_000
    );

    await ctx.step(
      "cleanup",
      async () => {
        if (bot) {
          const inRaid = plain(
            await chat(
              ctx,
              bot,
              "/raid status",
              (text) => plain(text).includes("modules="),
              10_000
            ).catch(() => "")
          );
          if (field(inRaid, "players") !== "0") {
            await chat(
              ctx,
              bot,
              "/raid leave",
              (text) => plain(text).includes("戻り") || plain(text).includes("いません"),
              10_000
            ).catch(() => {});
          }
        }
        await rcon(ctx, `deop ${BOT}`);
        opped = false;
        return "deop";
      },
      45_000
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
