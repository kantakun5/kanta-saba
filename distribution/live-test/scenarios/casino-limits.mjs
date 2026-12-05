// B-084 / B-140. Do not run in the implementation chat.
// Do not fund with /fugujobs grant — that raises today's jobs gross and the cap.
// The bot needs at least 100.00 coin already (a plain /fugu transfer is fine).
// Player chat stays 11 seconds apart.
//
// 1. /slot odds shows 98.00% and 賭け金込み (not 賭け金+).
// 2. /slot 1.00 is refused by the 100.00 minimum stake (最低賭け金).
// 3. /slot luck apple then /slot 100.00: a 2x win moves the balance by +100.00
//    (receive 200.00, stake included). +200.00 would be the old stake-return plus multiplier.
//    The chat must not say 賭け金返却済み.
// 4. /slot 10001 is still the per-bet cap (上限超過).
// 5. /tax: if today's jobs gross is under 10000, /slot 10000 is refused by the daily
//    cap (仕事で稼ぐ) even though 10000 is inside the per-bet max.
//    If gross is already 10000 or more, that 10000 bet is not sent.

export const budgetMs = 8 * 60 * 1000;

const BOT = "fugubot1";
const COMMAND_GAP_MS = 11_000;

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

function parseBalance(text) {
  const match = strip(text).match(/残高=([0-9]+(?:\.[0-9]+)?)/);
  if (!match) throw new Error(`no balance in: ${strip(text)}`);
  return Number(match[1]);
}

function cents(value) {
  return Math.round(value * 100);
}

export async function run(ctx) {
  const lastCmd = new Map();
  let bot = null;

  async function rcon(command) {
    return strip(await ctx.rcon.command(command));
  }

  async function pause() {
    const at = (lastCmd.get(BOT) || 0) + COMMAND_GAP_MS;
    const wait = at - Date.now();
    if (wait > 0) await ctx.sleep(wait);
    lastCmd.set(BOT, Date.now());
  }

  async function command(text, pred, timeout = 20_000) {
    await pause();
    const heard = pred ? ctx.bots.waitMessage(bot, (line) => pred(strip(line)), timeout) : null;
    bot.chat(text);
    return heard ? strip(await heard) : "";
  }

  async function collect(text, timeout = 4_000) {
    await pause();
    const seen = [];
    const onMsg = (message) => seen.push(strip(message));
    bot.on("messagestr", onMsg);
    bot.chat(text);
    await ctx.sleep(timeout);
    bot.removeListener("messagestr", onMsg);
    return seen.join("\n");
  }

  try {
    await ctx.step("参加", async () => {
      bot = await ctx.bots.join(BOT);
      await ctx.sleep(1_000);
      await rcon(`op ${BOT}`);
      return bot.username;
    }, 90_000);

    await ctx.step("配当の説明", async () => {
      const body = await collect("/slot odds", 4_000);
      ctx.note(body.slice(0, 400));
      if (!body.includes("98.00")) throw new Error(body);
      if (!body.includes("賭け金込み")) throw new Error(body);
      if (body.includes("賭け金+")) throw new Error(body);
      return "98.00 賭け金込み";
    }, 30_000);

    let gross = 0;
    await ctx.step("今日の仕事", async () => {
      const body = await collect("/tax", 4_000);
      ctx.note(body.slice(0, 400));
      if (body.includes("まだありません") || body.includes("読めません")) {
        gross = 0;
      } else {
        const match = body.match(/Jobs 収入\s+([0-9]+(?:\.[0-9]+)?)/);
        if (!match) throw new Error(`tax: ${body.slice(0, 240)}`);
        gross = Number(match[1]);
      }
      ctx.note(`jobs gross ${gross}`);
      return `gross ${gross}`;
    }, 30_000);

    await ctx.step("最低賭け金100", async () => {
      const line = await command(
        "/slot 1.00",
        (text) => text.includes("最低賭け金") || text.includes("上限") || text.includes("不正")
      );
      if (!line.includes("最低賭け金") || !line.includes("100.00")) throw new Error(line);
      return line;
    }, 30_000);

    await ctx.step("1回の上限", async () => {
      const line = await command("/slot 10001", (text) => text.includes("上限") || text.includes("不正"));
      if (!line.includes("上限超過")) throw new Error(line);
      if (line.includes("仕事で稼ぐ")) throw new Error(line);
      return line;
    }, 30_000);

    const limit = Math.max(1000, gross);
    if (limit < 10000) {
      await ctx.step("日次枠が10000を拒む", async () => {
        const line = await command(
          "/slot 10000",
          (text) => text.includes("仕事で稼ぐ") || text.includes("上限超過") || text.includes("仮押さえ")
        );
        ctx.note(line);
        if (!line.includes("仕事で稼ぐ")) throw new Error(line);
        if (!line.includes("残り")) throw new Error(line);
        if (line.includes("上限超過")) throw new Error(line);
        return line;
      }, 30_000);
    } else {
      ctx.note(`jobs gross ${gross} makes the cap ${limit}, so /slot 10000 is not sent`);
    }

    await ctx.step("リンゴを強制", async () => {
      const line = await command("/slot luck apple", (text) => text.includes("リンゴ") || text.includes("必要") || text.includes("テスト"));
      if (!line.includes("リンゴ")) throw new Error(line);
      return line;
    }, 30_000);

    await ctx.step("2倍は賭け金込み", async () => {
      const before = parseBalance(await command("/fugu balance", (text) => text.includes("の残高=")));
      if (before < 100) {
        throw new Error(`balance ${before} < 100. Fund without /fugujobs grant`);
      }
      await pause();
      const heard = ctx.bots.waitMessage(
        bot,
        (line) => {
          const text = strip(line);
          return text.includes("当たり") || text.includes("はずれ") || text.includes("仕事で稼ぐ") || text.includes("失敗");
        },
        40_000
      );
      bot.chat("/slot 100.00");
      const line = strip(await heard);
      ctx.note(line);
      if (line.includes("仕事で稼ぐ")) {
        ctx.note("daily cap already spent; payout delta not checked");
        return line;
      }
      if (!line.includes("当たり") || !line.includes("賭け金込み")) throw new Error(line);
      if (line.includes("賭け金返却済み")) throw new Error(line);
      const after = parseBalance(await command("/fugu balance", (text) => text.includes("の残高=")));
      if (cents(after - before) !== 10_000) {
        throw new Error(`delta ${after - before} (want +100.00). before=${before} after=${after}`);
      }
      return `${before} -> ${after}`;
    }, 90_000);
  } finally {
    if (bot) {
      try {
        await command("/slot luck off", (text) => text.includes("本番") || text.includes("解除") || text.includes("テスト"));
      } catch (err) {
        ctx.note(`luck off: ${err.message}`);
      }
    }
  }
}
