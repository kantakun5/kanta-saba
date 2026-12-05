// B-075: /baltop order matches fugu_coin balance_projections.
// Console `fugujobs grant` pays the three online bots different amounts (Jobs tax
// may keep less than the grant). After the ledger moves, each bot runs /baltop.
// Player commands stay 11 seconds apart. Expected rank is the same filter as
// CashTopCore: PLAYER rows, not system:*, not the treasury uuid, richest first,
// player id ascending on a tie. The 60s cache is filled only after every grant.
// Bots are fugubot1..3. Do not point this at the production copy.

import crypto from "node:crypto";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { spawnSync } from "node:child_process";

export const budgetMs = 6 * 60 * 1000;

const BOTS = ["fugubot1", "fugubot2", "fugubot3"];
const GRANTS = { fugubot1: "120", fugubot2: "360", fugubot3: "240" };
const COMMAND_GAP_MS = 11_000;
const TREASURY = "00000000-0000-0000-0000-000000000001";

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

function offlineUuid(name) {
  const hash = crypto.createHash("md5").update(`OfflinePlayer:${name}`, "utf8").digest();
  hash[6] = (hash[6] & 0x0f) | 0x30;
  hash[8] = (hash[8] & 0x3f) | 0x80;
  const hex = hash.toString("hex");
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

function dbFile(serverHome) {
  return path.join(serverHome, "plugins", "FuguCore", "fugu-core.db");
}

function sqlJson(db, sql, params) {
  const script = [
    "import sqlite3, json, sys, time",
    "db, sql, params = sys.argv[1], sys.argv[2], json.loads(sys.argv[3])",
    'uri = "file:" + db + "?mode=ro"',
    "last = 'sqlite'",
    "for attempt in range(6):",
    "    try:",
    "        con = sqlite3.connect(uri, uri=True, timeout=8)",
    "        try:",
    "            cur = con.execute(sql, params)",
    "            cols = [d[0] for d in cur.description] if cur.description else []",
    "            print(json.dumps([dict(zip(cols, row)) for row in cur.fetchall()], ensure_ascii=True))",
    "            break",
    "        finally:",
    "            con.close()",
    "    except sqlite3.OperationalError as err:",
    "        last = str(err)",
    "        if 'locked' not in last and 'busy' not in last:",
    "            raise",
    "        time.sleep(0.25)",
    "else:",
    "    raise SystemExit(last)",
    "",
  ].join("\n");
  const py = path.join(os.tmpdir(), `fugu-money-top-sql-${process.pid}.py`);
  fs.writeFileSync(py, script, "utf8");
  const uriPath = db.replaceAll("\\", "/");
  let last = "sql failed";
  for (let attempt = 1; attempt <= 3; attempt += 1) {
    const res = spawnSync("python", [py, uriPath, sql, JSON.stringify(params || [])], {
      encoding: "utf8",
      windowsHide: true,
    });
    if (res.status === 0) return JSON.parse(res.stdout || "[]");
    last = (res.stderr || res.stdout || "sql failed").trim().slice(0, 400);
    if (!/locked|busy/i.test(last) || attempt === 3) break;
  }
  throw new Error(last);
}

function minorOf(groupedWhole, frac) {
  const negative = String(groupedWhole).startsWith("-");
  const whole = Number(String(groupedWhole).replace("-", "").replaceAll(",", ""));
  const minor = whole * 100 + Number(frac);
  return negative ? -minor : minor;
}

function parseBoard(lines) {
  const rows = [];
  let own = null;
  let header = false;
  let excluded = false;
  let missing = false;
  let failed = false;
  for (const raw of lines) {
    const line = strip(raw).trim();
    if (line.includes("所持金トップ10")) header = true;
    if (line.includes("読み取れませんでした") || line.includes("まだ使えません")) failed = true;
    if (line.includes("ランキングの対象外")) excluded = true;
    if (line.includes("まだ記録されていません")) missing = true;
    const self = line.match(/あなたの順位:\s*(\d+)位\s+(-?[0-9,]+)\.(\d{2})\s+ふぐコイン/);
    if (self) {
      own = { rank: Number(self[1]), minor: minorOf(self[2], self[3]) };
      continue;
    }
    const top = line.match(/(\d+)位\s+(\S+)\s+(-?[0-9,]+)\.(\d{2})\s+ふぐコイン/);
    if (top) rows.push({ rank: Number(top[1]), name: top[2], minor: minorOf(top[3], top[4]) });
  }
  return { header, rows, own, excluded, missing, failed };
}

function rankPopulation(rows) {
  const best = new Map();
  for (const row of rows) {
    const playerId = String(row.player_id || "");
    const accountId = String(row.account_id || "");
    const kind = String(row.account_kind || "");
    if (kind !== "PLAYER" || !playerId || playerId === TREASURY) continue;
    if (/^system:/i.test(accountId)) continue;
    const balance = Number(row.balance_minor);
    const prev = best.get(playerId);
    if (prev == null || balance > prev) best.set(playerId, balance);
  }
  const ordered = [...best.entries()].sort((a, b) => {
    if (a[1] !== b[1]) return b[1] - a[1];
    if (a[0] < b[0]) return -1;
    if (a[0] > b[0]) return 1;
    return 0;
  });
  return ordered.map(([playerId, balance], index) => ({
    playerId,
    balance,
    rank: index + 1,
  }));
}

export async function run(ctx) {
  const serverHome = process.env.FUGU_SERVER;
  if (!serverHome) throw new Error("FUGU_SERVER is not set");
  const folder = path.basename(serverHome.replace(/[\\/]+$/, ""));
  if (serverHome.includes("コピー") || serverHome.includes("26.2 - ") || !(folder === "26.2" || /^slot-[1-9]\d*$/.test(folder))) {
    throw new Error(`refusing server path ${serverHome}`);
  }
  const database = dbFile(serverHome);
  const bots = {};
  const chats = {};
  const uuids = {};
  const lastCmd = new Map();

  function chatOf(bot) {
    return chats[bot.username];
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

  function attachChat(bot) {
    const lines = [];
    const onMsg = (message) => lines.push(strip(message));
    bot.on("messagestr", onMsg);
    chats[bot.username] = {
      lines,
      stop() {
        bot.removeListener("messagestr", onMsg);
      },
    };
  }

  async function until(label, pred, timeoutMs) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      const value = pred();
      if (value) return value;
      await ctx.sleep(250);
    }
    throw new Error(`${label} timed out`);
  }

  function balances(ids) {
    if (ids.length === 0) return new Map();
    const marks = ids.map(() => "?").join(", ");
    const rows = sqlJson(
      database,
      `SELECT account_id, balance_minor FROM balance_projections WHERE currency_id = 'fugu_coin' AND account_id IN (${marks})`,
      ids.map((id) => `player:${id}:fugu_coin`)
    );
    const map = new Map();
    for (const id of ids) map.set(id, 0);
    for (const row of rows) {
      const account = String(row.account_id);
      const id = account.split(":")[1];
      map.set(id, Number(row.balance_minor));
    }
    return map;
  }

  function population() {
    return rankPopulation(
      sqlJson(
        database,
        `SELECT a.player_id AS player_id, a.account_id AS account_id, a.account_kind AS account_kind,
                bp.balance_minor AS balance_minor
         FROM balance_projections bp
         JOIN accounts a ON a.account_id = bp.account_id
         WHERE bp.currency_id = 'fugu_coin'`,
        []
      )
    );
  }

  try {
    await ctx.step(
      "plugins",
      async () => {
        const plugins = await rcon("plugins");
        for (const name of ["FuguCore", "FuguPlayerUx", "FuguJobsBridge"]) {
          if (!plugins.includes(name)) throw new Error(`plugins list missing ${name}: ${plugins.slice(0, 300)}`);
        }
        return "FuguCore FuguPlayerUx FuguJobsBridge";
      },
      20_000
    );

    await ctx.step(
      "join three bots",
      async () => {
        for (const name of BOTS) {
          const bot = await ctx.bots.join(name, 90_000);
          bot.physicsEnabled = false;
          bots[name] = bot;
          attachChat(bot);
          await rcon(`gamemode survival ${name}`);
          await rcon(`effect give ${name} minecraft:slow_falling 1000000 0 true`);
          await rcon(`effect give ${name} minecraft:resistance 1000000 4 true`);
          const version = bot.version == null ? "" : String(bot.version);
          if (version !== "26.1") throw new Error(`${name} joined as ${version || "unknown"}, want 26.1 via Via`);
          ctx.note(`${name} version=${version} uuid=${bot.uuid}`);
        }
        return "fugubot1..3 as 26.1";
      },
      200_000
    );

    await ctx.step(
      "grant different balances",
      async () => {
        const before = {};
        for (const name of BOTS) {
          const fromBot = String(bots[name].uuid || "").toLowerCase();
          const offline = offlineUuid(name);
          const ids = [];
          if (/^[0-9a-f-]{36}$/.test(fromBot)) ids.push(fromBot);
          if (!ids.includes(offline)) ids.push(offline);
          before[name] = { ids, money: balances(ids) };
        }
        for (const name of BOTS) {
          const reply = await rcon(`fugujobs grant ${name} ${GRANTS[name]}`);
          ctx.note(`grant ${name} ${GRANTS[name]}: ${reply.slice(0, 180)}`);
          if (!reply.includes("通します") || !reply.includes(name)) {
            throw new Error(`grant refused: ${reply}`);
          }
        }
        let chosen;
        try {
          chosen = await until(
            "grants settle",
            () => {
              const next = {};
              for (const name of BOTS) {
                const now = balances(before[name].ids);
                const moved = before[name].ids.filter((id) => now.get(id) > before[name].money.get(id));
                if (moved.length !== 1) return null;
                next[name] = moved[0];
              }
              return next;
            },
            20_000
          );
        } catch (err) {
          const dump = BOTS.map((name) => {
            const now = balances(before[name].ids);
            const parts = before[name].ids.map(
              (id) => `${id}:${before[name].money.get(id)}->${now.get(id)}`
            );
            return `${name} ${parts.join(",")}`;
          }).join("; ");
          throw new Error(`${err.message}; ${dump}`);
        }
        for (const name of BOTS) uuids[name] = chosen[name];
        const board = population();
        const summary = BOTS.map((name) => {
          const row = board.find((entry) => entry.playerId === uuids[name]);
          if (!row) throw new Error(`${name} missing from ledger after grant`);
          return `${name} rank ${row.rank} minor ${row.balance}`;
        }).join("; ");
        ctx.note(summary);
        const ranks = BOTS.map((name) => board.find((entry) => entry.playerId === uuids[name]).rank);
        if (new Set(ranks).size !== 3) throw new Error(`bots did not land on three ranks: ${summary}`);
        return summary;
      },
      40_000
    );

    await ctx.step(
      "baltop matches ledger order",
      async () => {
        const board = population();
        let shot = false;
        const seen = [];
        for (const name of BOTS) {
          const bot = bots[name];
          const expected = board.find((entry) => entry.playerId === uuids[name]);
          if (!expected) throw new Error(`${name} disappeared from the ledger`);
          await pause(bot);
          const mark = chatOf(bot).lines.length;
          bot.chat("/baltop");
          let parsed;
          try {
            parsed = await until(
            `${name} /baltop`,
            () => {
              const slice = chatOf(bot).lines.slice(mark);
              const boardText = parseBoard(slice);
              if (!boardText.header) return null;
              if (boardText.failed) {
                throw new Error(`${name} baltop failed: ${slice.slice(-8).join(" | ").slice(0, 400)}`);
              }
              const inTop = expected.rank <= 10;
              if (inTop) return boardText.rows.some((entry) => entry.rank === expected.rank) ? boardText : null;
              return boardText.own ? boardText : null;
            },
            20_000
          );
          } catch (err) {
            const tail = chatOf(bot).lines.slice(mark).slice(-12).join(" | ");
            throw new Error(`${err.message}; chat=${tail.slice(0, 500)}`);
          }
          if (parsed.excluded || parsed.missing) {
            throw new Error(`${name} should be ranked: ${chatOf(bot).lines.slice(mark).slice(-8).join(" | ")}`);
          }
          if (expected.rank <= 10) {
            if (parsed.own) throw new Error(`${name} rank ${expected.rank} still printed a personal line`);
            const row = parsed.rows.find((entry) => entry.rank === expected.rank);
            if (!row) throw new Error(`${name} missing rank ${expected.rank}: ${JSON.stringify(parsed.rows)}`);
            if (row.minor !== expected.balance) {
              throw new Error(`${name} amount ${row.minor} != ledger ${expected.balance}`);
            }
            if (row.name !== name && row.name !== uuids[name]) {
              throw new Error(`${name} shown as ${row.name}`);
            }
          } else if (!parsed.own || parsed.own.rank !== expected.rank || parsed.own.minor !== expected.balance) {
            throw new Error(
              `${name} personal rank ${JSON.stringify(parsed.own)} != ledger rank ${expected.rank} minor ${expected.balance}`
            );
          }
          const text = chatOf(bot).lines.slice(mark).join(" | ");
          if (text.includes(TREASURY)) throw new Error(`treasury uuid leaked into /baltop: ${text.slice(0, 400)}`);
          seen.push(`${name}=${expected.rank}`);
          if (!shot) {
            shot = true;
            await ctx.shot(bot, "所持金トップ");
          }
        }
        const order = [...BOTS].sort((a, b) => {
          const left = board.find((entry) => entry.playerId === uuids[a]);
          const right = board.find((entry) => entry.playerId === uuids[b]);
          return left.rank - right.rank;
        });
        return `${seen.join(", ")}; richest first ${order.join(" > ")}`;
      },
      90_000
    );
  } finally {
    for (const name of BOTS) {
      if (chats[name]) chats[name].stop();
    }
  }
}
