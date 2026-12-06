// B-200: Verify companion-required=true enforces configuration-phase handshake gate.
// Non-MOD clients (Mineflayer) must be disconnected with MISSING_MOD before world join.

export const budgetMs = 3 * 60 * 1000;

export const configSwaps = [
  { target: "plugins/FuguCore/config.yml", overlay: "overlays/companion-required-true.yml" },
];

function joinPattern(name) {
  return new RegExp(`${name} joined the game|${name} がゲームに参加`);
}

export async function run(ctx) {
  await ctx.step(
    "gate enabled without fail-open",
    async () => {
      const fullLog = ctx.log.textSince(0);
      if (/companion-required=true is not supported yet/i.test(fullLog)) {
        throw new Error("FuguCore still logged legacy fail-open warning");
      }
      const line = await ctx.log.waitFor(
        /Companion configuration gate: required=true/,
        15_000
      );
      return line;
    },
    20_000
  );

  await ctx.step(
    "server starts empty",
    async () => {
      const reply = (await ctx.rcon.command("list")).trim();
      if (!/There are 0 of a max/.test(reply)) {
        throw new Error(`expected 0 players online, got: ${reply}`);
      }
      return reply;
    },
    15_000
  );

  await ctx.step(
    "non-mod fugubot1 rejected in configuration with MISSING_MOD",
    async () => {
      const logStart = ctx.log.length();
      let kickErr = null;
      try {
        await ctx.bots.join("fugubot1", 25_000);
      } catch (err) {
        kickErr = err;
      }
      if (!kickErr) {
        throw new Error("non-MOD fugubot1 unexpectedly joined the world");
      }
      const msg = String(kickErr.message || kickErr);
      if (!msg.includes("MISSING_MOD") || !msg.includes("Fugu Companion")) {
        throw new Error(`unexpected kick message for fugubot1: ${msg}`);
      }
      const rejectLine = await ctx.log.waitForSince(
        /CONFIGURE reject profile=.* reason=MISSING_MOD/,
        10_000,
        logStart
      );
      await ctx.sleep(600);
      const slice = ctx.log.textSince(logStart);
      if (joinPattern("fugubot1").test(slice)) {
        throw new Error("fugubot1 triggered world join event despite MISSING_MOD reject");
      }
      const listReply = (await ctx.rcon.command("list")).trim();
      if (!/There are 0 of a max/.test(listReply)) {
        throw new Error(`expected 0 players after reject, got: ${listReply}`);
      }
      return `kick=${msg.slice(0, 160)} | log=${rejectLine.text}`;
    },
    40_000
  );

  await ctx.step(
    "non-mod fugubot2 also rejected cleanly on sequential connect",
    async () => {
      const logStart = ctx.log.length();
      let kickErr = null;
      try {
        await ctx.bots.join("fugubot2", 25_000);
      } catch (err) {
        kickErr = err;
      }
      if (!kickErr) {
        throw new Error("non-MOD fugubot2 unexpectedly joined the world");
      }
      const msg = String(kickErr.message || kickErr);
      if (!msg.includes("MISSING_MOD")) {
        throw new Error(`unexpected kick message for fugubot2: ${msg}`);
      }
      const rejectLine = await ctx.log.waitForSince(
        /CONFIGURE reject profile=.* reason=MISSING_MOD/,
        10_000,
        logStart
      );
      await ctx.sleep(500);
      const slice = ctx.log.textSince(logStart);
      if (joinPattern("fugubot2").test(slice)) {
        throw new Error("fugubot2 triggered world join event despite MISSING_MOD reject");
      }
      return `kick=${msg.slice(0, 140)} | log=${rejectLine.text}`;
    },
    40_000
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
}
