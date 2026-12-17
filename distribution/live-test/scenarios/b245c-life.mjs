// B-245c P1-11: FuguLife 2-Bot live verification (verification-fixture=true slot only).
// 1. fugubot1/fugubot2 join, FuguLife + FuguCommandHub enabled, no FuguLife startup failure
// 2. life.db read-only: fixture bootstrap (profiles/jobs/quest sets/quests/qgen/state_version/clock)
// 3. /life on both bots without error chat
// 4. /life vfx FLV1 verification chat
// 5. /life1 fugubot2 consent-verification prompt + /life2 preparing message, no FuguLife log errors
// No file deletion or config writes here; DB/server restore is done by the outer procedure.

import { spawnSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";

export const budgetMs = 5 * 60 * 1000;

export const configSwaps = [
  { target: "plugins/FuguCore/config.yml", overlay: "overlays/b245c-life.yml" },
];

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

function assertVerify(serverHome) {
  if (!serverHome) throw new Error("FUGU_SERVER is not set");
  const folder = path.basename(serverHome.replace(/[\\/]+$/, ""));
  if (
    serverHome.includes("コピー") ||
    serverHome.includes("26.2 - ") ||
    !(folder === "26.2" || /^slot-[1-9]\d*$/.test(folder) || /^b238-ephemeral(?:-[a-z0-9]+)+$/i.test(folder))
  ) {
    throw new Error(`refusing non-verify server path: ${serverHome}`);
  }
}

function sqlJson(db, sql, params = []) {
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
  const py = path.join(os.tmpdir(), `fugu-b245c-sql-${process.pid}.py`);
  fs.writeFileSync(py, script, "utf8");
  try {
    const res = spawnSync("python", [py, db.replaceAll("\\", "/"), sql, JSON.stringify(params)], {
      encoding: "utf8",
      windowsHide: true,
    });
    if (res.status !== 0) {
      throw new Error((res.stderr || res.stdout || "sql failed").trim().slice(0, 400));
    }
    return JSON.parse(res.stdout || "[]");
  } finally {
    try {
      fs.unlinkSync(py);
    } catch {}
  }
}

export async function run(ctx) {
  const serverHome = process.env.FUGU_SERVER;
  assertVerify(serverHome);
  const lifeDb = path.join(serverHome, "plugins", "FuguLife", "life.db");
  let bot1 = null;
  let bot2 = null;

  function lQuery(sql, params = []) {
    return sqlJson(lifeDb, sql, params);
  }

  function scalar(sql, params = []) {
    const row = lQuery(sql, params)[0];
    if (!row) return null;
    const value = row.c ?? Object.values(row)[0];
    return value === undefined ? null : Number(value);
  }

  async function waitUntil(label, fn, timeoutMs = 20_000, pollMs = 250) {
    const deadline = Date.now() + timeoutMs;
    let lastErr = "";
    while (Date.now() < deadline) {
      try {
        const result = await fn();
        if (result) return result;
      } catch (err) {
        lastErr = String(err);
      }
      await ctx.sleep(pollMs);
    }
    throw new Error(`timeout waiting for ${label}${lastErr ? `: ${lastErr}` : ""}`);
  }

  async function collectChatBurst(bot, commandText, settleMs = 1_200) {
    const lines = [];
    const onMsg = (msg) => {
      const s = strip(msg);
      if (s) lines.push(s);
    };
    bot.on("messagestr", onMsg);
    try {
      bot.chat(commandText);
      await ctx.sleep(settleMs);
    } finally {
      bot.removeListener("messagestr", onMsg);
    }
    return lines;
  }

  function fuguLifeLogErrors() {
    const scan = ctx.log.scanErrors();
    return scan.lines.filter((line) => /FuguLife|dev\.fugu\.life/.test(line.text));
  }

  function assertNoFuguLifeLogErrors(where) {
    const hits = fuguLifeLogErrors();
    if (hits.length > 0) {
      throw new Error(
        `FuguLife log errors at ${where}: ${hits.slice(0, 3).map((h) => h.text).join(" || ").slice(0, 600)}`
      );
    }
  }

  function fixtureSnapshot() {
    const profiles = scalar("SELECT COUNT(*) AS c FROM life_profiles");
    const versions = lQuery("SELECT player_uuid, state_version FROM life_profiles ORDER BY player_uuid");
    const jobs = scalar("SELECT COUNT(*) AS c FROM life_job_progress");
    const jobsPerPlayer = lQuery(
      "SELECT player_uuid, COUNT(*) AS c FROM life_job_progress GROUP BY player_uuid ORDER BY player_uuid"
    );
    const sets = scalar("SELECT COUNT(*) AS c FROM life_daily_quest_sets");
    const quests = scalar("SELECT COUNT(*) AS c FROM life_daily_quests");
    const questsPerPlayer = lQuery(
      "SELECT player_uuid, COUNT(*) AS c FROM life_daily_quests GROUP BY player_uuid ORDER BY player_uuid"
    );
    const journal = lQuery(
      "SELECT player_uuid, request_id, prev_state_version, post_state_version " +
        "FROM life_request_journal WHERE request_id LIKE 'qgen:%' ORDER BY player_uuid, request_id"
    );
    const clockRows = scalar("SELECT COUNT(*) AS c FROM life_clock_state");
    return { profiles, versions, jobs, jobsPerPlayer, sets, quests, questsPerPlayer, journal, clockRows };
  }

  function fixtureReady(snap) {
    if (snap.profiles !== 2) return `life_profiles=${snap.profiles} (expected 2)`;
    if (snap.jobs !== 14) return `life_job_progress=${snap.jobs} (expected 14)`;
    if (snap.sets !== 2) return `life_daily_quest_sets=${snap.sets} (expected 2)`;
    if (snap.quests !== 6) return `life_daily_quests=${snap.quests} (expected 6)`;
    for (const row of snap.versions) {
      if (Number(row.state_version) !== 1) {
        return `state_version=${row.state_version} for ${row.player_uuid} (expected 1)`;
      }
    }
    for (const row of snap.jobsPerPlayer) {
      if (Number(row.c) !== 7) return `jobs for ${row.player_uuid}=${row.c} (expected 7)`;
    }
    for (const row of snap.questsPerPlayer) {
      if (Number(row.c) !== 3) return `quests for ${row.player_uuid}=${row.c} (expected 3)`;
    }
    if (!snap.journal || snap.journal.length < 2) {
      return `qgen journal rows=${snap.journal ? snap.journal.length : 0} (expected >=2)`;
    }
    const journalPlayers = new Set(snap.journal.map((r) => r.player_uuid));
    if (journalPlayers.size < 2) return "qgen journal does not cover both players";
    for (const row of snap.journal) {
      if (row.prev_state_version === null || row.post_state_version === null) {
        return `qgen prev/post is null for ${row.player_uuid}`;
      }
      if (Number(row.post_state_version) !== Number(row.prev_state_version) + 1) {
        return (
          `qgen prev/post mismatch for ${row.player_uuid}: ` +
          `${row.prev_state_version} -> ${row.post_state_version} (expected +1)`
        );
      }
    }
    if (!snap.clockRows || snap.clockRows < 1) return `life_clock_state rows=${snap.clockRows} (expected >=1)`;
    return "";
  }

  try {
    await ctx.step("1. 参加とプラグイン有効確認 (FuguLife/FuguCommandHub)", async () => {
      const rawPlugins = String(await ctx.rcon.command("plugins"));
      const pluginsOut = strip(rawPlugins);
      for (const name of ["FuguLife", "FuguCommandHub"]) {
        if (!pluginsOut.includes(name)) {
          throw new Error(`expected plugin ${name} in plugins output: ${pluginsOut.slice(0, 600)}`);
        }
      }
      const logText = ctx.log.textSince(0);
      for (const pattern of [
        /Error occurred while enabling FuguLife/,
        /FuguLife の DB を開けませんでした/,
        /FuguLife のデータフォルダを作成できませんでした/,
      ]) {
        if (pattern.test(logText)) {
          throw new Error(`FuguLife startup failure found in server log: ${pattern}`);
        }
      }
      assertNoFuguLifeLogErrors("startup");

      bot1 = await ctx.bots.join(BOT1, 90_000);
      bot2 = await ctx.bots.join(BOT2, 90_000);
      bot1.physicsEnabled = false;
      bot2.physicsEnabled = false;
      await ctx.rcon.command(`gamemode survival ${BOT1}`);
      await ctx.rcon.command(`gamemode survival ${BOT2}`);
      await ctx.rcon.command(`clear ${BOT1}`);
      await ctx.rcon.command(`clear ${BOT2}`);
      await ctx.sleep(500);
      const lifeLine = pluginsOut
        .split(/\r?\n/)
        .find((line) => line.includes("FuguLife"));
      return `plugins: ${lifeLine ? lifeLine.trim() : "FuguLife/FuguCommandHub listed"}; joined ${BOT1}/${BOT2}`;
    }, 180_000);

    await ctx.step("2. 検証fixture初期化を life.db で確認", async () => {
      if (!fs.existsSync(lifeDb)) {
        throw new Error(`missing life.db at ${lifeDb}`);
      }
      const snap = await waitUntil(
        "verification fixture bootstrap",
        () => {
          const current = fixtureSnapshot();
          const reason = fixtureReady(current);
          if (reason) throw new Error(reason);
          return current;
        },
        20_000,
        500
      );
      return (
        `profiles=${snap.profiles} jobs=${snap.jobs} (7/player) questSets=${snap.sets} ` +
        `quests=${snap.quests} (3/player) state_version=1 qgenRows=${snap.journal.length} clockRows=${snap.clockRows}`
      );
    }, 30_000);

    await ctx.step("3. /life を両ボットで実行 (エラーなし)", async () => {
      for (const [bot, name] of [
        [bot1, BOT1],
        [bot2, BOT2],
      ]) {
        const lines = await collectChatBurst(bot, "/life", 1_500);
        const joined = lines.join("\n");
        if (/生活職コマンドの処理に失敗しました|生活職カタログ未設定のため表示できません/.test(joined)) {
          throw new Error(`${name} /life error chat: ${joined.slice(0, 400)}`);
        }
        ctx.note(`${name} /life chat: ${lines.length ? lines.join(" | ").slice(0, 300) : "(no chat)"}`);
      }
      assertNoFuguLifeLogErrors("/life");
      return `${BOT1} /life ok, ${BOT2} /life ok`;
    }, 30_000);

    await ctx.step("4. /life vfx 描画検証を送信確認", async () => {
      const heard = ctx.bots.waitMessage(
        bot1,
        (line) => strip(line).includes("FLV1") && strip(line).includes("描画検証"),
        15_000
      );
      bot1.chat("/life vfx");
      const msg = strip(await heard);
      ctx.note(`/life vfx: ${msg.slice(0, 200)}`);
      assertNoFuguLifeLogErrors("/life vfx");
      return `vfx ok: ${msg.slice(0, 120)}`;
    }, 30_000);

    await ctx.step("5. 同意検証コマンド (/life1・/life2) とログ確認", async () => {
      const heard1 = ctx.bots.waitMessage(
        bot1,
        (line) => strip(line).includes("同意検証プロンプトを") && strip(line).includes(BOT2),
        15_000
      );
      bot1.chat(`/life1 ${BOT2}`);
      const msg1 = strip(await heard1);
      ctx.note(`/life1 ${BOT2}: ${msg1.slice(0, 200)}`);

      const heard2 = ctx.bots.waitMessage(
        bot2,
        (line) => strip(line).includes("スロット2") && strip(line).includes("準備中"),
        15_000
      );
      bot2.chat("/life2");
      const msg2 = strip(await heard2);
      ctx.note(`/life2: ${msg2.slice(0, 200)}`);

      await ctx.sleep(500);
      assertNoFuguLifeLogErrors("consent verification");
      return `consent prompt /life1 ok + /life2 preparing message ok: ${BOT1}->${BOT2} (FuguLife log errors=0)`;
    }, 45_000);
  } finally {
    try {
      if (bot1) {
        try {
          bot1.quit("done");
        } catch {}
      }
      if (bot2) {
        try {
          bot2.quit("done");
        } catch {}
      }
      if (typeof ctx.bots?.disconnect === "function") {
        await ctx.bots.disconnect();
      }
    } catch {}
  }
}
