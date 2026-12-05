// B-133 (Phase 3): FuguCombat reborn P3 live verification.
// Covers: /combat studio OP gate, studio enter + studio dummy spawn + combat mode/souls,
// playback/frame/speed/reload/capture/stop commands, and studio exit dummy cleanup.
// Player chat commands stay 11 seconds apart (command-spam-threshold-seconds=10).

export const budgetMs = 6 * 60 * 1000;

const BOT = "fugubot1";
const COMMAND_GAP_MS = 11_000;
const DUMMY_TAG = "fugu_combat_training_dummy";
const STUDIO_DUMMY_TAG = "fugu_combat_studio_dummy";

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

async function rcon(ctx, command) {
  return strip(await ctx.rcon.command(command));
}

async function waitStudioDummySpawned(ctx, bot, timeoutMs = 8_000) {
  const deadline = Date.now() + timeoutMs;
  let lastExists = "";
  while (Date.now() < deadline) {
    lastExists = await rcon(
      ctx,
      `execute at ${BOT} if entity @e[tag=${STUDIO_DUMMY_TAG},distance=..10]`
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
  throw new Error(`studio dummy did not spawn in front of ${BOT}: rcon=${lastExists}`);
}

export async function run(ctx) {
  let bot = null;
  let opped = false;
  let lastCommandAt = 0;

  async function waitCommandGap() {
    const wait = lastCommandAt + COMMAND_GAP_MS - Date.now();
    if (wait > 0) await ctx.sleep(wait);
  }

  async function sendCommand(command, predicate = null, timeoutMs = 15_000) {
    await waitCommandGap();
    lastCommandAt = Date.now();
    if (!predicate) {
      bot.chat(command);
      await ctx.sleep(600);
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
      "join_and_setup",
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
        await rcon(ctx, `kill @e[tag=${STUDIO_DUMMY_TAG}]`);
        await rcon(ctx, `kill @e[tag=${DUMMY_TAG}]`);
        await rcon(ctx, `execute at ${BOT} run kill @e[type=!player,distance=..30]`);

        const classReply = await sendCommand(
          "/class hunter",
          (text) => text.includes("戦闘ジョブ") || text.includes("ハンター")
        );
        return classReply;
      },
      120_000
    );

    await ctx.step(
      "studio_admin_gate",
      async () => {
        await rcon(ctx, `deop ${BOT}`);
        opped = false;
        await ctx.sleep(300);

        const deniedReply = await sendCommand(
          "/combat studio enter",
          (text) => text.includes("OPのみ")
        );
        if (!deniedReply.includes("OPのみ")) {
          throw new Error(`expected OPのみ rejection, got: ${deniedReply}`);
        }

        opped = true;
        await rcon(ctx, `op ${BOT}`);
        await ctx.sleep(300);
        return deniedReply;
      },
      45_000
    );

    await ctx.step(
      "studio_enter_and_dummy",
      async () => {
        const enterReply = await sendCommand(
          "/combat studio enter",
          (text) => text.includes("[Studio]") && text.includes("開始")
        );
        const statusReply = await sendCommand(
          "/combat status",
          (text) => text.includes("[Combat]") && text.includes("モード:")
        );
        if (!statusReply.includes("戦闘モード") || !statusReply.includes("ソウル:100/")) {
          throw new Error(`expected 戦闘モード and ソウル:100/, got: ${statusReply}`);
        }

        const { existsReply, entity: dummy } = await waitStudioDummySpawned(ctx, bot);
        await bot.lookAt(dummy.position.offset(0, 1.1, 0), true);
        await ctx.sleep(400);
        await ctx.shot(bot, "01-studio-dummy");

        return `${enterReply} | ${statusReply} | dummy=${existsReply}`;
      },
      60_000
    );

    await ctx.step(
      "studio_playback_and_capture_commands",
      async () => {
        const listReply = await sendCommand(
          "/combat studio list",
          (text) => text.includes("hunter_ult")
        );
        const playReply = await sendCommand(
          "/combat studio play hunter_ult 0.5",
          (text) => text.includes("[Studio]") && text.includes("再生: hunter_ult")
        );
        const pauseReply = await sendCommand(
          "/combat studio pause",
          (text) => text.includes("[Studio]") && text.includes("一時停止")
        );
        const frameReply = await sendCommand(
          "/combat studio frame 14",
          (text) => text.includes("[Studio]") && text.includes("14F")
        );
        const speedReply = await sendCommand(
          "/combat studio speed 0.25",
          (text) => text.includes("[Studio]") && text.includes("0.25x")
        );
        const reloadReply = await sendCommand(
          "/combat studio reload",
          (text) => text.includes("[Studio]") && text.includes("ホットリロード")
        );
        const captureReply = await sendCommand(
          "/combat studio capture hunter_ult",
          (text) => text.includes("[Studio]") && text.includes("撮影")
        );
        const stopReply = await sendCommand(
          "/combat studio stop",
          (text) => text.includes("[Studio]") && text.includes("停止")
        );

        return [
          listReply,
          playReply,
          pauseReply,
          frameReply,
          speedReply,
          reloadReply,
          captureReply,
          stopReply,
        ].join(" | ");
      },
      150_000
    );

    await ctx.step(
      "studio_exit_and_cleanup",
      async () => {
        const exitReply = await sendCommand(
          "/combat studio exit",
          (text) => text.includes("[Studio]") && text.includes("終了")
        );
        await ctx.sleep(300);

        const ifRemaining = await rcon(
          ctx,
          `execute at ${BOT} if entity @e[tag=${STUDIO_DUMMY_TAG},distance=..15]`
        );
        const unlessRemaining = await rcon(
          ctx,
          `execute at ${BOT} unless entity @e[tag=${STUDIO_DUMMY_TAG},distance=..15]`
        );
        if (/passed/i.test(ifRemaining) || !/passed/i.test(unlessRemaining)) {
          throw new Error(
            `studio dummy still present after exit: if=${ifRemaining} unless=${unlessRemaining}`
          );
        }

        await rcon(ctx, `kill @e[tag=${STUDIO_DUMMY_TAG}]`);
        await rcon(ctx, `kill @e[tag=${DUMMY_TAG}]`);
        await rcon(ctx, `execute at ${BOT} run kill @e[type=!player,distance=..30]`);
        await rcon(ctx, `clear ${BOT}`);
        await rcon(ctx, "fill 9990 149 9990 10010 155 10010 minecraft:air");
        await rcon(ctx, "forceload remove 9990 9990 10010 10010");
        await rcon(ctx, `deop ${BOT}`);
        opped = false;

        return `${exitReply} | studio_dummy_gone=${unlessRemaining}`;
      },
      60_000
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
    if (opped) {
      try {
        await rcon(ctx, `deop ${BOT}`);
      } catch {
        // harness cleanup also deops
      }
    }
  }
}
