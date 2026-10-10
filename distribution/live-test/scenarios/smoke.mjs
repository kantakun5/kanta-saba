// Minimal harness smoke. Does not start or stop a hunt.
// The OP check sends `/hunt arena` without `here`, which only prints the operator usage line.

const COMMAND_GAP_MS = 11_000;

function joinPattern(name) {
  return new RegExp(`${name} joined the game|${name} がゲームに参加`);
}

export async function run(ctx) {
  let bot1 = null;
  let bot2 = null;
  let releaseOp = false;
  try {
    await ctx.step(
      "rcon list",
      async () => {
        const reply = await ctx.rcon.command("list");
        if (!reply || !reply.trim()) throw new Error("empty rcon list reply");
        return reply.trim();
      },
      20_000
    );

    await ctx.step(
      "join fugubot1",
      async () => {
        const logWait = ctx.log.waitFor(joinPattern("fugubot1"), 90_000);
        bot1 = await ctx.bots.join("fugubot1", 90_000);
        const line = await logWait;
        await ctx.shot(bot1, "参加後");
        const state = ctx.bots.state(bot1);
        return `${line} health=${state.health} food=${state.food} effects=${Object.keys(state.effects).length}`;
      },
      120_000
    );

    await ctx.step(
      "join fugubot2",
      async () => {
        const logWait = ctx.log.waitFor(joinPattern("fugubot2"), 90_000);
        bot2 = await ctx.bots.join("fugubot2", 90_000);
        const line = await logWait;
        const state = ctx.bots.state(bot2);
        return `${line} health=${state.health} food=${state.food} effects=${Object.keys(state.effects).length}`;
      },
      120_000
    );

    await ctx.step(
      "chat between bots",
      async () => {
        const token = `fugu-smoke-${Date.now()}`;
        const heard = ctx.bots.waitMessage(bot2, (text) => text.includes(token), 20_000);
        const logged = ctx.log.waitFor(new RegExp(token), 20_000);
        bot1.chat(token);
        const message = await heard;
        const line = await logged;
        return `bot2=${message} log=${line}`;
      },
      30_000
    );

    await ctx.step(
      "fugu balance",
      async () => {
        const heard = ctx.bots.waitMessage(bot1, (text) => text.includes("の残高="), 20_000);
        bot1.chat("/fugu balance");
        return await heard;
      },
      30_000
    );

    await ctx.step(
      "op hunt reply",
      async () => {
        await ctx.sleep(COMMAND_GAP_MS);
        releaseOp = true;
        await ctx.rcon.command("op fugubot1");
        let reply = "";
        for (let attempt = 1; attempt <= 3; attempt += 1) {
          const heard = ctx.bots.waitMessage(bot1, (text) => text.includes("arena here"), 12_000);
          bot1.chat("/hunt arena");
          try {
            reply = await heard;
          } catch (err) {
            reply = "";
            ctx.note(`hunt reply attempt ${attempt}: ${err.message}`);
          }
          if (reply && !reply.includes("OP") && !reply.includes("のみ")) return reply;
          await ctx.sleep(COMMAND_GAP_MS);
        }
        throw new Error(`OP-only hunt reply missing: ${reply}`);
      },
      120_000
    );

    await ctx.step(
      "no fugu/via errors",
      async () => {
        const scan = ctx.log.scanErrors();
        if (scan.fuguOrViaCount > 0) {
          const sample = scan.lines
            .filter((line) => line.fuguOrVia)
            .slice(0, 3)
            .map((line) => line.text)
            .join(" || ");
          throw new Error(sample || `fugu/via errors=${scan.fuguOrViaCount}`);
        }
        return `newErrorCount=${scan.total} fuguVia=0`;
      },
      10_000
    );
  } finally {
    if (releaseOp) {
      try {
        await ctx.rcon.command("deop fugubot1");
      } catch (err) {
        ctx.note(`deop fugubot1 failed: ${err.message}`);
      }
    }
  }
}
