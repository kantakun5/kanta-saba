// B-073 price basket on the verify Paper server. Do not run this file by itself.
// The parent runs: live-test.ps1 -Scenario price-basket
//
// Shows /bukka for the five Oracle prices (same numbers as /fuguai prices),
// the wage guide, the basket total, then yesterday and seven business days ago
// (Tokyo 02:00) after a fixture row is planted in plugins/FuguCommandHub/bukka-daily.txt.
// The original file is put back before the scenario returns. fugubot2 and fugubot3 are not joined.
// Permission is default true, so the bot is not opped. One player command, so
// the 11s spam gap does not apply. RCON commands are not player chat.

import fs from "node:fs";
import path from "node:path";

export const budgetMs = 6 * 60 * 1000;

const COMMAND_GAP_MS = 11_000;
const ITEMS = [
  { id: "minecraft:bread", label: "パン" },
  { id: "minecraft:oak_log", label: "オーク原木" },
  { id: "minecraft:iron_ingot", label: "鉄インゴット" },
  { id: "minecraft:coal", label: "石炭" },
  { id: "minecraft:ender_pearl", label: "エンドパール" },
];

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

function assertVerify(serverHome) {
  if (!serverHome) throw new Error("FUGU_SERVER is not set");
  const folder = path.basename(serverHome.replace(/[\\/]+$/, ""));
  if (serverHome.includes("コピー") || serverHome.includes("26.2 - ") || !(folder === "26.2" || /^slot-[1-9]\d*$/.test(folder))) {
    throw new Error(`refusing server path ${serverHome}`);
  }
}

function tokyoDate(offsetDays) {
  const shifted = new Date(Date.now() + 9 * 60 * 60 * 1000);
  let year = shifted.getUTCFullYear();
  let month = shifted.getUTCMonth();
  let day = shifted.getUTCDate();
  if (shifted.getUTCHours() < 2) {
    const prev = new Date(Date.UTC(year, month, day) - 24 * 60 * 60 * 1000);
    year = prev.getUTCFullYear();
    month = prev.getUTCMonth();
    day = prev.getUTCDate();
  }
  const base = new Date(Date.UTC(year, month, day));
  base.setUTCDate(base.getUTCDate() + offsetDays);
  const y = base.getUTCFullYear();
  const m = String(base.getUTCMonth() + 1).padStart(2, "0");
  const d = String(base.getUTCDate()).padStart(2, "0");
  return `${y}-${m}-${d}`;
}

const WAGE_LINES = [
  "目安（レベル1、税の前、ふぐコイン/時）",
  "鉱夫（石掘り）  約2000",
  "ハンター  約2000",
  "漁師  約1800",
  "農家  約1500",
  "木こり  約800",
];

function assertWages(flat) {
  for (const line of WAGE_LINES) assertLine(flat, line);
}

function minorFromOracleText(text) {
  const trimmed = String(text).trim();
  if (/[eE]/.test(trimmed)) throw new Error(`scientific oracle price ${trimmed}`);
  if (!/^\d+(\.\d+)?$/.test(trimmed)) throw new Error(`oracle price ${trimmed}`);
  const [whole, frac = ""] = trimmed.split(".");
  const digits = (frac + "000").slice(0, 3);
  let minor = Number(whole) * 100 + Number(digits.slice(0, 2));
  if (digits[2] >= "5") minor += 1;
  if (!Number.isSafeInteger(minor) || minor <= 0) throw new Error(`minor ${trimmed}`);
  return minor;
}

function coins(minor) {
  const whole = Math.floor(Math.abs(minor) / 100);
  const frac = String(Math.abs(minor) % 100)
    .padStart(2, "0")
    .replace(/0+$/, "");
  return frac ? `${whole}.${frac}` : String(whole);
}

function signed(delta) {
  if (delta === 0) return "±0";
  return `${delta > 0 ? "+" : "-"}${coins(Math.abs(delta))}`;
}

function parseOracle(text) {
  const prices = new Map();
  const re = /(minecraft:[a-z0-9_]+)=([0-9]+(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?)/g;
  let match;
  while ((match = re.exec(text))) prices.set(match[1], match[2]);
  return prices;
}

function assertLine(flat, line) {
  const text = strip(flat);
  let from = 0;
  while (from <= text.length) {
    const idx = text.indexOf(line, from);
    if (idx < 0) break;
    const after = text.charAt(idx + line.length);
    if (after === "" || !/[0-9.（]/.test(after)) return;
    from = idx + 1;
  }
  throw new Error(`missing [${line}] in ${text.slice(0, 900)}`);
}

function itemLine(label, minor, change) {
  const line = `${label}  ${coins(minor)}`;
  return change ? `${line}（${change}）` : line;
}

function dayLine(date, units) {
  const parts = [date];
  for (const item of ITEMS) parts.push(`${item.id}=${units.get(item.id)}`);
  return parts.join(" ");
}

function readDays(text) {
  const days = new Map();
  for (const raw of String(text).split(/\r?\n/)) {
    const line = raw.trim();
    if (!line || line.startsWith("#")) continue;
    days.set(line.split(/\s+/)[0], line);
  }
  return days;
}

function historyText(days) {
  const lines = ["# fugu-bukka 1", "# scale 2"];
  for (const date of [...days.keys()].sort()) lines.push(days.get(date));
  return `${lines.join("\n")}\n`;
}

export async function run(ctx) {
  const serverHome = process.env.FUGU_SERVER;
  assertVerify(serverHome);
  const file = path.join(serverHome, "plugins", "FuguCommandHub", "bukka-daily.txt");
  const parked = `${file}.live-bak`;
  let backup = null;
  let priced = null;
  const lastCmd = new Map();
  ctx.note("fugubot2 and fugubot3 are not joined");
  ctx.note("menu slot 33 is covered by HubCatalogTest; this scenario checks /bukka");

  function restore() {
    let restored = false;
    try {
      if (backup) {
        fs.mkdirSync(path.dirname(file), { recursive: true });
        fs.writeFileSync(file, backup);
      } else {
        fs.rmSync(file, { force: true });
      }
      restored = true;
    } catch (err) {
      ctx.note(`history restore failed: ${err && err.message ? err.message : err}`);
    }
    if (restored) fs.rmSync(parked, { force: true });
  }

  async function rcon(command) {
    return strip(await ctx.rcon.command(command));
  }

  async function pause(bot) {
    const at = (lastCmd.get(bot.username) || 0) + COMMAND_GAP_MS;
    const wait = at - Date.now();
    if (wait > 0) await ctx.sleep(wait);
    lastCmd.set(bot.username, Date.now());
  }

  try {
    await ctx.step(
      "oracle",
      async () => {
        const blob = await rcon("fuguai prices");
        const raw = parseOracle(blob);
        const minors = new Map();
        for (const item of ITEMS) {
          if (!raw.has(item.id)) throw new Error(`oracle missing ${item.id}`);
          const minor = minorFromOracleText(raw.get(item.id));
          if (minor <= 20) throw new Error(`${item.id} minor ${minor} is too small to plant a week row`);
          minors.set(item.id, minor);
        }
        let total = 0;
        for (const minor of minors.values()) total += minor;
        const summary =
          ITEMS.map((item) => `${item.id}=${raw.get(item.id)}`).join(" ") + ` total=${coins(total)}`;
        ctx.note(summary);
        priced = { minors, total };
        return summary;
      },
      20_000
    );

    await ctx.step(
      "no history",
      async () => {
        if (fs.existsSync(file)) {
          backup = fs.readFileSync(file);
          fs.renameSync(file, parked);
        }
        const blob = await rcon("bukka");
        if (blob.includes("初期値") || blob.includes("（昨日") || blob.includes("（先週")) {
          throw new Error(`unexpected basket text: ${blob.slice(0, 900)}`);
        }
        assertLine(blob, "物価かご（1個ずつ、ふぐコイン）");
        assertWages(blob);
        for (const item of ITEMS) assertLine(blob, itemLine(item.label, priced.minors.get(item.id), ""));
        assertLine(blob, `合計  ${coins(priced.total)}`);
        assertLine(blob, "昨日と先週の差は、記録が溜まってから出ます");
        const body = fs.readFileSync(file, "utf8");
        if (!body.includes("# fugu-bukka 1") || !body.includes("# scale 2") || !body.includes(tokyoDate(0))) {
          throw new Error(`snapshot header missing: ${body.slice(0, 400)}`);
        }
        for (const item of ITEMS) {
          const token = `${item.id}=${priced.minors.get(item.id)}`;
          if (!body.includes(token)) throw new Error(`snapshot missing ${token}`);
        }
        return "seed lines, no delta";
      },
      20_000
    );

    const deltaLines = ITEMS.map((item) => itemLine(item.label, priced.minors.get(item.id), "昨日 +0.1、先週 +0.2"));
    const deltaTotal = `合計  ${coins(priced.total)}（昨日 +0.5、先週 +1）`;

    await ctx.step(
      "yesterday and last week",
      async () => {
        const days = readDays(fs.readFileSync(file, "utf8"));
        const yesterday = new Map();
        const week = new Map();
        for (const item of ITEMS) {
          const minor = priced.minors.get(item.id);
          yesterday.set(item.id, minor - 10);
          week.set(item.id, minor - 20);
        }
        days.set(tokyoDate(-1), dayLine(tokyoDate(-1), yesterday));
        days.set(tokyoDate(-7), dayLine(tokyoDate(-7), week));
        fs.writeFileSync(file, historyText(days), "utf8");
        const blob = await rcon("bukka");
        if (blob.includes("初期値")) {
          throw new Error(`delta basket used a fallback: ${blob.slice(0, 900)}`);
        }
        assertLine(blob, "物価かご（1個ずつ、ふぐコイン）");
        assertWages(blob);
        for (const line of deltaLines) assertLine(blob, line);
        assertLine(blob, deltaTotal);
        if (blob.includes("記録が溜まって")) throw new Error("history footer still shown");
        return deltaTotal;
      },
      20_000
    );

    await ctx.step(
      "player chat",
      async () => {
        const bot = await ctx.bots.join("fugubot1");
        const lines = [];
        bot.on("messagestr", (message) => lines.push(strip(message).trim()));
        await pause(bot);
        const start = lines.length;
        const heard = ctx.bots.waitMessage(bot, (line) => strip(line).startsWith("合計"), 20_000);
        bot.chat("/bukka");
        await heard;
        await ctx.sleep(400);
        const got = lines.slice(start);
        const blob = got.join("\n");
        if (blob.includes("初期値")) {
          throw new Error(`player basket: ${blob.slice(0, 900)}`);
        }
        for (const line of WAGE_LINES) {
          if (!got.includes(line)) throw new Error(`player missing [${line}] in ${blob.slice(0, 900)}`);
        }
        for (const line of deltaLines) {
          if (!got.includes(line)) throw new Error(`player missing [${line}] in ${blob.slice(0, 900)}`);
        }
        if (!got.includes(deltaTotal)) throw new Error(`player missing total in ${blob.slice(0, 900)}`);
        await ctx.shot(bot, "物価かご");
        return got.join(" | ").slice(0, 500);
      },
      90_000
    );
  } finally {
    restore();
  }
}
