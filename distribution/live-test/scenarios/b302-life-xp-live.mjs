// B-302 残検証 V-06/V-13: lumber ミニオンの生活職 XP 隔離ライブ検証。
// 非OP fugubot1 がオーナーの lumber ミニオン（b302-fixture-lumber.mjs で
// (10030,150,10000) に設置済み）の周囲へ原木を供給し、ミニオンの刈り取りで
// 増えた actions が FuguLife へ帰属記録され、HARVESTER_CHEF の XP が付くことを
// Life DB 上で確認する。bot は OP にしない。
//
// 指揮官の事前準備（本シナリオの前提）:
// - ミニオン (10030,150,10000) の AxMinions DB `tool` CLOB を既存 lumber 行から
//   複製し actions=0 にリセット済み
// - FuguLife 導入済み・overhaul flags（life-xp-enabled 等）有効
// - forceload 10020 9990 10045 10010 の永続化済み（本シナリオでも再確認する）
// - プローブ間隔は 5 分。参加直後はプラグイン有効化+5秒の初回プローブより後を
//   前提とするため、2回目プローブで XP が付く想定で待つ（最大 11 分）。
//
// Life DB の実テーブル/列名（fugu-life 実装から確認）:
// - recordAttributedActivity (LifeActivityService.java) は JOB_XP のみを
//   1トランザクションで受理し、次を書く:
//   * life_activity_parents: canonical_parent_id, source_id, operation_id,
//     player_uuid, job_id, action_key, count, day_key, activity_seq,
//     accepted_at_ms, parent_status='ACTIVE'
//     （source_id='fugu_minions'、action_key='minion_action_lumber'、
//       job_id=1=HARVESTER_CHEF / LifeJobKey.stableId、LifeMinionPricing.java）
//   * life_activity_branch_reservations: reward_branch='JOB_XP',
//     reserved_gained_xp = 凍結された獲得XP
//   * life_activity_branch_claims: reward_branch='JOB_XP',
//     result_id='job_xp:<canonical_parent_id>', claimed_at_ms
//   * life_job_progress: player_uuid+job_id=1 の UPDATE
//     (level, xp_in_level, total_xp, xp_carry_rem) = XP 保存先
//   * life_request_journal / life_clock_state も同トランザクションで更新
// - 本シナリオは node:sqlite の DatabaseSync（readOnly）で上記 parent を
//   (player_uuid=fugubot1 UUID, source_id, action_key, job_id, accepted_at_ms>=
//   runStartedMs) に限定してポーリングし、JOB_XP 予約+claim+job_progress 行の
//   揃いをもって PASS とする。他プレイヤーのデータは照会も出力もしない。

import fs from "node:fs";
import path from "node:path";
import { DatabaseSync } from "node:sqlite";

export const budgetMs = 12 * 60 * 1000;

const BOT = "fugubot1";
// fugubot1 の offline UUID（OfflinePlayer:fugubot1 の md5 v3）。
const OWNER_UUID = "cb6b4337-d129-3943-88eb-75710f561fa2";
// LifeJobKey.HARVESTER_CHEF の stableId（LifeSkillService.java）。
const HARVESTER_CHEF_JOB_ID = 1;
const SOURCE_ID = "fugu_minions";
const ACTION_KEY = "minion_action_lumber";
// ミニオン設置ブロック。この座標は原木配置で絶対に上書きしない。
const MINION_AT = { x: 10030, y: 150, z: 10000 };
const WAIT_MS = 11 * 60 * 1000;
const POLL_INTERVAL_MS = 15_000;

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

export async function run(ctx) {
  const serverHome = process.env.FUGU_SERVER;
  assertVerify(serverHome);
  const lifeDb = path.join(serverHome, "plugins", "FuguLife", "life.db");
  let bot = null;
  let runStartedMs = 0;

  async function rcon(command) {
    return strip(await ctx.rcon.command(command));
  }

  function assertRconOk(command, reply) {
    if (/unknown command|不明なコマンド|failed|失敗|error|エラー|cannot|できません|invalid|無効/i.test(reply)) {
      throw new Error(`${command} -> ${reply.slice(0, 240)}`);
    }
    return reply;
  }

  async function rconOk(command) {
    return assertRconOk(command, await rcon(command));
  }

  // node:sqlite で Life DB を readOnly 照会する（ポーリング毎に開閉し鮮度を保つ）。
  function queryAllOnce(sql, params = []) {
    const db = new DatabaseSync(lifeDb, { readOnly: true });
    try {
      try {
        db.exec("PRAGMA busy_timeout = 5000;");
      } catch {
        // busy_timeout 設定失敗は照会自体の成否にしない（下の再試行で吸収する）。
      }
      return db.prepare(sql).all(...params);
    } finally {
      db.close();
    }
  }

  async function queryAll(sql, params = []) {
    let lastErr = null;
    for (let attempt = 1; attempt <= 6; attempt += 1) {
      try {
        return queryAllOnce(sql, params);
      } catch (err) {
        lastErr = err;
        if (!/busy|locked/i.test(String(err && err.message ? err.message : err)) || attempt === 6) {
          throw err;
        }
        await ctx.sleep(500);
      }
    }
    throw lastErr;
  }

  // runStartedMs 以降に受理された fugu_minions 由来の lumber アクティビティ。
  // 予約（reserved_gained_xp）と claim（result_id / claimed_at_ms）を同時取得する。
  async function acceptedRows() {
    return queryAll(
      "SELECT p.canonical_parent_id AS canonical_parent_id, p.source_id AS source_id, " +
        "p.operation_id AS operation_id, p.player_uuid AS player_uuid, p.job_id AS job_id, " +
        "p.action_key AS action_key, p.count AS count, p.day_key AS day_key, " +
        "p.activity_seq AS activity_seq, p.accepted_at_ms AS accepted_at_ms, " +
        "p.parent_status AS parent_status, p.lv_start AS lv_start, " +
        "r.reward_branch AS reward_branch, r.reserved_gained_xp AS reserved_gained_xp, " +
        "r.reserved_payout_minor AS reserved_payout_minor, " +
        "c.result_id AS result_id, c.claimed_at_ms AS claimed_at_ms " +
        "FROM life_activity_parents p " +
        "LEFT JOIN life_activity_branch_reservations r " +
        "ON r.canonical_parent_id = p.canonical_parent_id AND r.reward_branch = 'JOB_XP' " +
        "LEFT JOIN life_activity_branch_claims c " +
        "ON c.canonical_parent_id = p.canonical_parent_id AND c.reward_branch = 'JOB_XP' " +
        "WHERE p.player_uuid = ? AND p.source_id = ? AND p.action_key = ? AND p.job_id = ? " +
        "AND p.accepted_at_ms >= ? " +
        "ORDER BY p.accepted_at_ms ASC, p.activity_seq ASC LIMIT 5",
      [OWNER_UUID, SOURCE_ID, ACTION_KEY, HARVESTER_CHEF_JOB_ID, runStartedMs]
    );
  }

  // XP 保存先（life_job_progress）の fugubot1 / HARVESTER_CHEF 行。
  async function jobProgressRow() {
    const rows = await queryAll(
      "SELECT player_uuid, job_id, level, xp_in_level, total_xp, xp_carry_rem " +
        "FROM life_job_progress WHERE player_uuid = ? AND job_id = ?",
      [OWNER_UUID, HARVESTER_CHEF_JOB_ID]
    );
    return rows[0] || null;
  }

  // fugubot1 限定の失敗時サマリ（他プレイヤーの行は一切照会しない）。
  async function failureSummary() {
    const totals = await queryAll(
      "SELECT COUNT(*) AS n_all, " +
        "COALESCE(SUM(CASE WHEN accepted_at_ms >= ? THEN 1 ELSE 0 END), 0) AS n_since_run " +
        "FROM life_activity_parents " +
        "WHERE player_uuid = ? AND source_id = ? AND action_key = ? AND job_id = ?",
      [runStartedMs, OWNER_UUID, SOURCE_ID, ACTION_KEY, HARVESTER_CHEF_JOB_ID]
    );
    const latest = await queryAll(
      "SELECT accepted_at_ms, activity_seq, count, day_key, parent_status " +
        "FROM life_activity_parents " +
        "WHERE player_uuid = ? AND source_id = ? AND action_key = ? AND job_id = ? " +
        "ORDER BY accepted_at_ms DESC, activity_seq DESC LIMIT 3",
      [OWNER_UUID, SOURCE_ID, ACTION_KEY, HARVESTER_CHEF_JOB_ID]
    );
    const job = await jobProgressRow();
    return { totals: totals[0] || null, latest, jobProgress: job };
  }

  await ctx.step(
    "precheck: FuguLife plugin loaded and life.db present with required tables",
    async () => {
      if (!fs.existsSync(lifeDb)) {
        throw new Error(`FuguLife life.db missing at ${lifeDb} (plugin not introduced?)`);
      }
      const plugins = await rcon("plugins");
      if (!plugins.includes("FuguLife")) {
        throw new Error(`FuguLife not in plugins output: ${plugins.slice(0, 400)}`);
      }
      const tables = await queryAll(
        "SELECT name FROM sqlite_master WHERE type = 'table' AND name IN " +
          "('life_activity_parents','life_activity_branch_reservations','life_activity_branch_claims','life_job_progress')"
      );
      const have = new Set(tables.map((r) => r.name));
      for (const t of [
        "life_activity_parents",
        "life_activity_branch_reservations",
        "life_activity_branch_claims",
        "life_job_progress",
      ]) {
        if (!have.has(t)) throw new Error(`life.db missing required table ${t} (present=[${[...have].join(",")}])`);
      }
      return `life.db present; FuguLife loaded; 4 required tables present`;
    },
    30_000
  );

  await ctx.step(
    "join fugubot1 and record runStartedMs",
    async () => {
      bot = await ctx.bots.join(BOT, 90_000);
      bot.physicsEnabled = false;
      await ctx.sleep(800);
      const reply = await rconOk("forceload add 10020 9990 10045 10010");
      ctx.note(`forceload recheck: ${reply.slice(0, 160)}`);
      // 参加直後は初回プローブより後という前提で、ここから先の受理行だけを新規とみなす。
      runStartedMs = Date.now();
      ctx.note(`runStartedMs=${runStartedMs} owner=${BOT} uuid=${OWNER_UUID}`);
      return `joined ${BOT}; runStartedMs=${runStartedMs}`;
    },
    120_000
  );

  await ctx.step(
    "place oak_log ring around minion (never overwriting the minion block)",
    async () => {
      const replies = [];
      let blocks = 0;
      for (const y of [150, 151, 152]) {
        const commands = [
          `fill 10027 ${y} 9997 10029 ${y} 10003 minecraft:oak_log`,
          `fill 10031 ${y} 9997 10033 ${y} 10003 minecraft:oak_log`,
          `fill 10030 ${y} 9997 10030 ${y} 9999 minecraft:oak_log`,
          `fill 10030 ${y} 10001 10030 ${y} 10003 minecraft:oak_log`,
        ];
        for (const command of commands) {
          // 左右スラブは x=10027..10029 / 10031..10033、前後列は x=10030 だが
          // z=9997..9999 / 10001..10003 のため、ミニオン中心列 (10030,*,10000)
          // を含む fill は一切送らない。
          const reply = await rconOk(command);
          replies.push(reply.slice(0, 80));
        }
        blocks += 21 + 21 + 3 + 3;
      }
      ctx.note(
        `oak_log ring placed: ${blocks} blocks (48 per layer x y=150..152, distance 1..3 ring); ` +
          `minion block (${MINION_AT.x},${MINION_AT.y},${MINION_AT.z}) untouched; replies=${replies.join(" | ")}`
      );
      return `${blocks} oak_logs placed around (${MINION_AT.x},${MINION_AT.y},${MINION_AT.z}); center column untouched`;
    },
    60_000
  );

  await ctx.step(
    "wait for new fugu_minions minion_action_lumber JOB_XP acceptance (max 11min)",
    async () => {
      const waitStartedMs = Date.now();
      const deadline = waitStartedMs + WAIT_MS;
      let lastMinuteNote = -1;
      for (;;) {
        const rows = await acceptedRows();
        const hit = rows.find(
          (r) =>
            r.parent_status === "ACTIVE" &&
            r.reward_branch === "JOB_XP" &&
            r.result_id != null &&
            r.claimed_at_ms != null
        );
        if (hit) {
          const job = await jobProgressRow();
          if (job) {
            const elapsedMs = Date.now() - runStartedMs;
            ctx.note(
              `accepted ${SOURCE_ID}/${ACTION_KEY} row=${JSON.stringify(hit)} jobProgress=${JSON.stringify(job)} elapsedMs=${elapsedMs}`
            );
            // step detail はランナーで 500 字に切られるため、要点を圧縮して返す。
            const compact = {
              elapsedMs,
              accepted_at_ms: hit.accepted_at_ms,
              activity_seq: hit.activity_seq,
              count: hit.count,
              day_key: hit.day_key,
              reserved_gained_xp: hit.reserved_gained_xp,
              reserved_payout_minor: hit.reserved_payout_minor,
              result_id: hit.result_id,
              claimed_at_ms: hit.claimed_at_ms,
              parent_status: hit.parent_status,
              job_id: hit.job_id,
              jobLevel: job.level,
              jobTotalXp: job.total_xp,
              jobXpInLevel: job.xp_in_level,
              jobXpCarryRem: job.xp_carry_rem,
            };
            return `XP accepted elapsedMs=${elapsedMs} ${JSON.stringify(compact)}`;
          }
        }
        if (Date.now() >= deadline) break;
        const elapsedMin = Math.floor((Date.now() - waitStartedMs) / 60_000);
        if (elapsedMin !== lastMinuteNote) {
          lastMinuteNote = elapsedMin;
          ctx.note(
            `waiting for life XP acceptance: elapsedMin=${elapsedMin} rowsSinceRun=${rows.length}`
          );
        }
        await ctx.sleep(POLL_INTERVAL_MS);
      }
      const summary = await failureSummary();
      throw new Error(
        `no new ${SOURCE_ID}/${ACTION_KEY} JOB_XP acceptance for ${BOT} within ${WAIT_MS}ms since runStartedMs=${runStartedMs}; summary=${JSON.stringify(summary)}`
      );
    },
    11 * 60 * 1000 + 30 * 1000
  );
}
