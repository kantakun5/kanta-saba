// B-245b Wave 2 Slice 1: Fugu Life 2-Bot live verification (verification-fixture=false).
// 1. Plugins enabled (FuguLife / FuguCombat / FuguEnchantBridge / FuguRpg), bots join.
// 2. Real quest generation without fixture: life.db has a daily quest set + 3 quests and
//    config.yml keeps verification-fixture: false. Bot1 has an ACTIVE MINER quest.
// 3. Mining natural/server-placed stone blocks by fugubot1 records real activity:
//    job XP, quest progress -> COMPLETED, LIFE_PAY outbox rows -> CONFIRMED via CurrencyService.
// No file deletion or config writes here; DB/currency server restore is done by the outer procedure.

import { spawnSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";

export const budgetMs = 6 * 60 * 1000;

export const configSwaps = [
  { target: "plugins/FuguCore/config.yml", overlay: "overlays/b245b-life-slice1.yml" },
];

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const ARENA_X = 50000;
const ARENA_Y = 151;
const ARENA_Z = 50000;
const TARGET = { x: 50000, y: 152, z: 49999 };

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
    "for attempt in range(8):",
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
  const py = path.join(os.tmpdir(), `fugu-b245b-sql-${process.pid}.py`);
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
    } catch {
      // ignore temp cleanup failure
    }
  }
}

export async function run(ctx) {
  const serverHome = process.env.FUGU_SERVER;
  assertVerify(serverHome);
  const lifeDb = path.join(serverHome, "plugins", "FuguLife", "life.db");
  const lifeConfig = path.join(serverHome, "plugins", "FuguLife", "config.yml");
  const combatPlayersYml = path.join(serverHome, "plugins", "FuguCombat", "players.yml");
  let bot1 = null;
  const lifeWire = { sessionGen: null, worldGen: null, statePages: 0, actionResults: [] };

  function i64(value) {
    const buf = Buffer.alloc(8);
    buf.writeBigInt64BE(BigInt(value), 0);
    return buf;
  }

  function i32(value) {
    const buf = Buffer.alloc(4);
    buf.writeInt32BE(Number(value), 0);
    return buf;
  }

  function str16(value) {
    const bytes = Buffer.from(String(value), "utf8");
    const len = Buffer.alloc(2);
    len.writeUInt16BE(bytes.length, 0);
    return Buffer.concat([len, bytes]);
  }

  function readU64(buf, offset) {
    return Number(buf.readBigInt64BE(offset));
  }

  function readStr16(buf, offset) {
    const len = buf.readUInt16BE(offset);
    const value = buf.toString("utf8", offset + 2, offset + 2 + len);
    return { value, next: offset + 2 + len };
  }

  function buildQuestClaim(sessionGen, worldGen, requestId, expectedVersion, deadlineMs, dayKey, slot, questDefVersion, targetVersion) {
    return Buffer.concat([
      Buffer.from([0x46, 0x4c, 0x4b, 0x31, 1, 0x05]),
      i64(sessionGen),
      i64(worldGen),
      str16(requestId),
      i64(expectedVersion),
      i64(deadlineMs),
      str16(dayKey),
      Buffer.from([slot & 0xff]),
      i32(questDefVersion),
      i64(targetVersion),
    ]);
  }

  function attachLifeWire(bot) {
    try {
      bot._client.write("custom_payload", {
        channel: "minecraft:register",
        data: Buffer.from(
          "fugu:life_s2c\0fugu:life_hud_s2c\0fugu:life_vfx_s2c\0fugu:life_c2s\0",
          "utf8"
        ),
      });
    } catch (err) {
      ctx.note(`register channels failed: ${err.message}`);
    }
    bot._client.on("custom_payload", (packet) => {
      try {
        const channel = packet.channel || packet.channelName;
        if (String(channel).startsWith("fugu:")) {
          lifeWire.channelsSeen = (lifeWire.channelsSeen || 0) + 1;
          if (lifeWire.channelsSeen <= 6) {
            ctx.note(`rx ${channel} len=${packet.data ? packet.data.length : 0}`);
          }
        }
        if (channel !== "fugu:life_s2c") return;
        const data = Buffer.isBuffer(packet.data) ? packet.data : Buffer.from(packet.data || []);
        if (data.length < 6 || data.readUInt32BE(0) !== 0x464c4631 || data[4] !== 1) return;
        const msgType = data[5];
        if (msgType === 0x01 && data.length >= 22) {
          lifeWire.sessionGen = readU64(data, 6);
          lifeWire.worldGen = readU64(data, 14);
          lifeWire.statePages += 1;
        } else if (msgType === 0x02 && data.length >= 24) {
          let off = 6;
          const sessionGen = readU64(data, off);
          off += 8;
          const worldGen = readU64(data, off);
          off += 8;
          const req = readStr16(data, off);
          off = req.next;
          const outcome = data[off];
          off += 1;
          const reason = readStr16(data, off);
          off = reason.next;
          const latestVersion = readU64(data, off);
          lifeWire.actionResults.push({
            sessionGen,
            worldGen,
            requestId: req.value,
            outcome,
            reasonCode: reason.value,
            latestVersion,
          });
        }
      } catch (err) {
        ctx.note(`custom_payload parse warning: ${err.message}`);
      }
    });
  }

  function lQuery(sql, params = []) {
    return sqlJson(lifeDb, sql, params);
  }

  function scalar(sql, params = []) {
    const row = lQuery(sql, params)[0];
    if (!row) return null;
    const value = row.c ?? Object.values(row)[0];
    return value === undefined || value === null ? null : Number(value);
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
    return scan.lines.filter((line) => /FuguLife|FuguCombat|dev\.fugu\.life/.test(line.text));
  }

  function assertNoFuguLogErrors(where) {
    const hits = fuguLifeLogErrors();
    if (hits.length > 0) {
      throw new Error(
        `${where} log errors: ${hits.slice(0, 3).map((h) => h.text).join(" || ").slice(0, 600)}`
      );
    }
  }

  function botUuid(name) {
    // Offline-mode UUID (Java UUID.nameUUIDFromBytes("OfflinePlayer:" + name), MD5 v3)
    const res = spawnSync(
      "python",
      [
        "-c",
        "import hashlib,uuid,sys\nd=bytearray(hashlib.md5(('OfflinePlayer:'+sys.argv[1]).encode()).digest());d[6]=(d[6]&0x0f)|0x30;d[8]=(d[8]&0x3f)|0x80;print(uuid.UUID(bytes=bytes(d)))",
        name,
      ],
      { encoding: "utf8", windowsHide: true }
    );
    if (res.status !== 0) throw new Error("offline uuid failed: " + (res.stderr || res.stdout));
    return res.stdout.trim();
  }

  try {
    await ctx.step("1. プラグイン有効・ボット参加・クリーン採掘アリーナ準備", async () => {
      const pluginsOut = strip(await ctx.rcon.command("plugins"));
      for (const name of ["FuguLife", "FuguCombat", "FuguEnchantBridge", "FuguRpg"]) {
        if (!pluginsOut.includes(name)) {
          throw new Error(`expected plugin ${name} in plugins output: ${pluginsOut.slice(0, 600)}`);
        }
      }
      const logText = ctx.log.textSince(0);
      for (const pattern of [
        /Error occurred while enabling FuguLife/,
        /Error occurred while enabling FuguCombat/,
        /FuguLife の DB を開けませんでした/,
      ]) {
        if (pattern.test(logText)) throw new Error(`startup failure found: ${pattern}`);
      }
      await ctx.rcon.command("difficulty peaceful");
      await ctx.sleep(400);
      bot1 = await ctx.bots.join(BOT1, 90_000);
      attachLifeWire(bot1);
      await ctx.rcon.command(`effect give ${BOT1} resistance 300 4 true`);
      const bot2 = await ctx.bots.join(BOT2, 90_000);
      await ctx.rcon.command(`effect give ${BOT2} resistance 300 4 true`);
      bot2.physicsEnabled = false;
      for (const cmd of [
        `forceload add 49990 49990 50010 50010`,
        `gamemode survival ${BOT1}`,
        `gamemode survival ${BOT2}`,
        `clear ${BOT1}`,
        `clear ${BOT2}`,
        `effect clear ${BOT1}`,
        `effect clear ${BOT2}`,
      ]) {
        await ctx.rcon.command(cmd);
      }
      await ctx.sleep(700);
      for (const cmd of [
        `fill 49990 150 49990 50010 150 50010 minecraft:stone`,
        `fill 49990 151 49990 50010 156 50010 minecraft:air`,
        `tp ${BOT1} 50000.5 151 50000.5 0 0`,
        `tp ${BOT2} 50008.5 151 50008.5 0 0`,
      ]) {
        const reply = strip(await ctx.rcon.command(cmd));
        if (!/Teleported/i.test(cmd) && /not loaded|error|invalid|unknown|failed/i.test(reply)) {
          throw new Error(`arena prep command failed: ${cmd} -> ${reply.slice(0, 160)}`);
        }
      }
      await ctx.rcon.command(`give ${BOT1} minecraft:diamond_pickaxe 1`);
      await ctx.rcon.command(`effect give ${BOT1} resistance 300 4 true`);
      await ctx.rcon.command(`effect give ${BOT2} resistance 300 4 true`);
      await waitUntil("pickaxe in inventory", () => {
        return bot1.inventory.items().some((it) => String(it.name).includes("diamond_pickaxe"));
      }, 8_000, 200);
      const tool = bot1.inventory.items().find((it) => String(it.name).includes("diamond_pickaxe"));
      await bot1.equip(tool, "hand");
      await ctx.sleep(400);
      ctx.note(
        `bot1 pos=${JSON.stringify(bot1.entity.position)} mode=${bot1.game.gameMode} held=${bot1.heldItem ? bot1.heldItem.name : "none"}`
      );
      for (const name of [BOT1, BOT2]) {
        const posReply = strip(await ctx.rcon.command(`data get entity ${name}`));
        const m = posReply.match(/-?\d+(?:\.\d+)?d?/g);
        if (m) ctx.note(`${name} data head: ${posReply.slice(0, 120)}`);
      }
      assertNoFuguLogErrors("startup");
      return `plugins ok, joined ${BOT1}/${BOT2}, clean arena at ${ARENA_X},${ARENA_Y},${ARENA_Z}`;
    }, 180_000);

    await ctx.step("2. fixture なしで実依頼が生成される (config false + life.db)", async () => {
      if (!fs.existsSync(lifeConfig)) throw new Error(`missing config: ${lifeConfig}`);
      const cfg = fs.readFileSync(lifeConfig, "utf8");
      if (!/verification-fixture:\s*false/.test(cfg)) {
        throw new Error("FuguLife/config.yml must keep verification-fixture: false");
      }
      const uuid = botUuid(BOT1);
      const snap = await waitUntil("real quest generation", () => {
        if (!fs.existsSync(lifeDb)) throw new Error("life.db not created");
        const sets = lQuery(
          "SELECT day_key, quest_def_version, catalog_fingerprint_sha256, tax_policy_version " +
            "FROM life_daily_quest_sets WHERE player_uuid=?",
          [uuid]
        );
        if (sets.length !== 1) throw new Error(`quest sets=${sets.length}`);
        const quests = lQuery(
          "SELECT slot, tier, job_id, template_id, goal, progress, status FROM life_daily_quests " +
            "WHERE player_uuid=? ORDER BY slot",
          [uuid]
        );
        if (quests.length !== 3) throw new Error(`quests=${quests.length}`);
        const jobs = scalar("SELECT COUNT(*) AS c FROM life_job_progress WHERE player_uuid=?", [uuid]);
        if (jobs !== 7) throw new Error(`jobs=${jobs}`);
        return { sets, quests };
      }, 25_000, 500);
      const minerQuests = snap.quests.filter((q) => Number(q.job_id) === 0 && Number(q.status) === 0);
      if (minerQuests.length === 0) {
        throw new Error(
          `no ACTIVE MINER quest for ${BOT1} today: ` +
            snap.quests.map((q) => `slot${q.slot}:job${q.job_id}:${q.template_id}:${q.status}`).join(",")
        );
      }
      const target = minerQuests[0];
      ctx.note(
        `questSet day=${snap.sets[0].day_key} def=${snap.sets[0].quest_def_version} ` +
          `miner slot=${target.slot} template=${target.template_id} goal=${target.goal}`
      );
      const lines = await collectChatBurst(bot1, "/life", 900);
      const joined = lines.join("\n");
      if (/生活職コマンドの処理に失敗しました|生活職カタログ未設定のため表示できません/.test(joined)) {
        throw new Error(`${BOT1} /life error chat: ${joined.slice(0, 400)}`);
      }
      assertNoFuguLogErrors("/life");
      return `fixture=false, quests=3, MINER slot=${target.slot} goal=${target.goal} template=${target.template_id}`;
    }, 45_000);

    await ctx.step("3. 採掘 → 実 XP・依頼進捗完了・報酬 outbox CONFIRMED", async () => {
      const uuid = botUuid(BOT1);
      const quest = lQuery(
        "SELECT slot, goal, reward_minor, reward_xp FROM life_daily_quests " +
          "WHERE player_uuid=? AND job_id=0 AND status=0 ORDER BY slot LIMIT 1",
        [uuid]
      )[0];
      if (!quest) throw new Error("MINER quest disappeared");
      const goal = Number(quest.goal);

      const tool = bot1.inventory.items().find((it) => String(it.name).includes("diamond_pickaxe"));
      if (tool && (!bot1.heldItem || !String(bot1.heldItem.name).includes("diamond_pickaxe"))) {
        try {
          await bot1.equip(tool, "hand");
        } catch (err) {
          ctx.note(`equip failed: ${err.message}`);
        }
      }

      for (let i = 0; i < goal; i++) {
        await ctx.rcon.command(
          `execute in minecraft:overworld run setblock ${TARGET.x} ${TARGET.y} ${TARGET.z} minecraft:stone`
        );
        const block = await waitUntil(
          `stone at ${TARGET.x},${TARGET.y},${TARGET.z} (#${i + 1})`,
          () => {
            const b = bot1.blockAt(
              new (bot1.entity.position.constructor)(TARGET.x, TARGET.y, TARGET.z)
            );
            return b && b.name === "stone" ? b : null;
          },
          5_000,
          100
        );
        await bot1.lookAt(block.position.offset(0.5, 0.5, 0.5), true);
        const digMs = bot1.digTime(block);
        let serverAir = false;
        let lastReply = "";
        for (let attempt = 1; attempt <= 3 && !serverAir; attempt++) {
          const t0 = Date.now();
          await Promise.race([
            bot1.dig(block, true),
            new Promise((_, reject) => setTimeout(() => reject(new Error(`dig timeout #${i + 1}`)), 12_000)),
          ]);
          for (let wait = 0; wait < 10 && !serverAir; wait++) {
            await ctx.sleep(150);
            lastReply = strip(
              await ctx.rcon.command(
                `execute in minecraft:overworld if block ${TARGET.x} ${TARGET.y} ${TARGET.z} minecraft:air`
              )
            );
            serverAir = /Test passed|passed/i.test(lastReply);
          }
          if (!serverAir && attempt < 3) {
            await ctx.rcon.command(
              `execute in minecraft:overworld run setblock ${TARGET.x} ${TARGET.y} ${TARGET.z} minecraft:stone`
            );
            await ctx.sleep(350);
          }
          if (i === 0 && attempt === 1) {
            ctx.note(
              `dig#1 elapsed=${Date.now() - t0}ms digTime=${digMs} serverAir=${serverAir} reply=${lastReply.slice(0, 80)} held=${bot1.heldItem ? bot1.heldItem.name : "none"}`
            );
          }
        }
        if (!serverAir) throw new Error(`server did not break target block at dig #${i + 1}`);
        await waitUntil(
          `parent row after dig #${i + 1}`,
          () => {
            const count = scalar(
              "SELECT COUNT(*) AS c FROM life_activity_parents WHERE player_uuid=?",
              [uuid]
            );
            return count >= i + 1;
          },
          8_000,
          150
        );
      }

      const state = await waitUntil("quest completed + xp", () => {
        const q = lQuery(
          "SELECT progress, status FROM life_daily_quests WHERE player_uuid=? AND slot=?",
          [uuid, quest.slot]
        )[0];
        const job = lQuery(
          "SELECT total_xp, level FROM life_job_progress WHERE player_uuid=? AND job_id=0",
          [uuid]
        )[0];
        if (!q || Number(q.progress) !== goal || Number(q.status) !== 1) {
          throw new Error(`quest progress=${q ? q.progress : "null"} status=${q ? q.status : "null"}`);
        }
        if (!job || Number(job.total_xp) <= 0) throw new Error("job total_xp not increased");
        return { q, job };
      }, 20_000, 250);

      // Non-main MINER (B-284): base stone 4 XP halved to 2 XP gained per block;
      // coin payout (300*goal) is unchanged.
      const expectedXp = 2 * goal;
      if (Number(state.job.total_xp) !== expectedXp) {
        throw new Error(`job total_xp=${state.job.total_xp} expected=${expectedXp} (stone base 4XP halved to 2XP x ${goal})`);
      }

      const outbox = await waitUntil("payout outbox all CONFIRMED", () => {
        const rows = lQuery(
          "SELECT business_id, payout_kind, status, gross_minor, net_minor, tax_delta_minor, " +
            "treasury_minor, burn_minor, attempt_count FROM life_payout_outbox " +
            "WHERE player_uuid=? AND payout_kind='LIFE_PAY' ORDER BY business_id",
          [uuid]
        );
        if (rows.length < goal) throw new Error(`LIFE_PAY outbox rows=${rows.length} (expected >= ${goal})`);
        if (!rows.every((r) => r.status === "CONFIRMED")) {
          throw new Error("outbox statuses=" + rows.map((r) => r.status).join(","));
        }
        return rows;
      }, 25_000, 500);

      const netSum = outbox.reduce((s, r) => s + Number(r.net_minor), 0);
      const grossSum = outbox.reduce((s, r) => s + Number(r.gross_minor), 0);
      if (grossSum !== 300 * goal || netSum !== 300 * goal) {
        throw new Error(`outbox sums gross=${grossSum} net=${netSum} expected=${300 * goal}`);
      }
      const claims = lQuery(
        "SELECT reward_branch, COUNT(*) AS c FROM life_activity_branch_claims " +
          "WHERE canonical_parent_id IN (SELECT canonical_parent_id FROM life_activity_parents WHERE player_uuid=?) " +
          "GROUP BY reward_branch",
        [uuid]
      );
      const claimMap = Object.fromEntries(claims.map((r) => [r.reward_branch, Number(r.c)]));
      for (const branch of ["COIN_PAYOUT", "JOB_XP", "QUEST_PROGRESS"]) {
        if ((claimMap[branch] || 0) < goal) {
          throw new Error(`claim branch ${branch}=${claimMap[branch] || 0} expected>=${goal}`);
        }
      }
      assertNoFuguLogErrors("mining");
      return (
        `mined ${goal} stone: jobXp=${state.job.total_xp} level=${state.job.level}, ` +
        `quest slot=${quest.slot} COMPLETED, outbox CONFIRMED ${outbox.length} rows ` +
        `gross=${grossSum} net=${netSum}`
      );
    }, 150_000);

    await ctx.step("4. ギルド依頼受取 (FLK1 QUEST_CLAIM) → 実コイン支給・ルーンXP還元", async () => {
      const uuid = botUuid(BOT1);
      const questRow = lQuery(
        "SELECT q.slot, q.goal, q.reward_minor, q.reward_xp, q.status AS qstatus, " +
          "q.quest_slot_version, q.template_id, q.progress, s.day_key, s.quest_def_version, s.bonus_target_job, " +
          "p.state_version FROM life_daily_quests q " +
          "JOIN life_daily_quest_sets s ON s.player_uuid=q.player_uuid AND s.day_key=q.day_key " +
          "JOIN life_profiles p ON p.player_uuid=q.player_uuid " +
          "WHERE q.player_uuid=? AND q.job_id=0 AND q.status=1 ORDER BY q.slot LIMIT 1",
        [uuid]
      )[0];
      if (!questRow) throw new Error("no COMPLETED MINER quest to claim");
      if (!lifeWire.sessionGen || !lifeWire.worldGen) {
        await collectChatBurst(bot1, "/life", 900);
        await waitUntil("state page session gens", () => lifeWire.sessionGen && lifeWire.worldGen, 8_000, 150);
      }
      const requestId = `slice1claim-${Date.now()}`;
      const targetVersion = Number(questRow.quest_slot_version);
      const frame = buildQuestClaim(
        lifeWire.sessionGen,
        lifeWire.worldGen,
        requestId,
        Number(questRow.state_version),
        Date.now() + 30_000,
        questRow.day_key,
        Number(questRow.slot),
        Number(questRow.quest_def_version),
        targetVersion
      );
      bot1._client.write("custom_payload", { channel: "fugu:life_c2s", data: frame });
      const result = await waitUntil(
        `ActionResult ${requestId}`,
        () => lifeWire.actionResults.find((r) => r.requestId === requestId),
        15_000,
        150
      );
      if (result.outcome !== 1 || result.reasonCode !== "OK") {
        throw new Error(`claim rejected outcome=${result.outcome} reason=${result.reasonCode} latest=${result.latestVersion} expectedVersion=${questRow.state_version}`);
      }

      const acceptRows = await waitUntil("quest claim acceptance", () => {
        const rows = lQuery(
          "SELECT slot, quest_slot_version, payout_business_id FROM life_quest_claim_acceptances " +
            "WHERE player_uuid=? AND day_key=? AND slot=?",
          [uuid, questRow.day_key, questRow.slot]
        );
        return rows.length === 1 ? rows : null;
      }, 10_000, 250);

      const claimOutbox = await waitUntil("LIFE_QUEST outbox CONFIRMED", () => {
        const rows = lQuery(
          "SELECT business_id, payout_kind, status, gross_minor, net_minor, tax_delta_minor, " +
            "treasury_minor, burn_minor, attempt_count FROM life_payout_outbox " +
            "WHERE business_id=?",
          [acceptRows[0].payout_business_id]
        );
        if (rows.length !== 1) throw new Error(`LIFE_QUEST outbox rows=${rows.length}`);
        if (rows[0].status !== "CONFIRMED") throw new Error(`LIFE_QUEST status=${rows[0].status}`);
        return rows[0];
      }, 25_000, 500);

      const rewardMinor = Number(questRow.reward_minor);
      if (Number(claimOutbox.gross_minor) !== rewardMinor) {
        throw new Error(`quest payout gross=${claimOutbox.gross_minor} expected=${rewardMinor}`);
      }
      if (Number(claimOutbox.net_minor) + Number(claimOutbox.treasury_minor) + Number(claimOutbox.burn_minor) !== rewardMinor) {
        throw new Error("quest payout leg mismatch");
      }

      // Quest fixed XP (250/600/1,200) is not multiplied by main/non-main bps (B-284 unchanged).
      const expectedRuneXp = Math.floor((Number(questRow.reward_xp) * 30) / 100);
      const readLifeXpValues = () => {
        if (!fs.existsSync(combatPlayersYml)) return [];
        const yml = fs.readFileSync(combatPlayersYml, "utf8");
        return [...yml.matchAll(/life-xp:\s*(\d+)/g)].map((m) => Number(m[1]));
      };
      const baselineLifeXp = Math.max(0, ...readLifeXpValues());
      await waitUntil("FuguCombat life-xp via LifeRuneXpSpi", () => {
        const values = readLifeXpValues();
        if (!values.some((v) => v >= baselineLifeXp + expectedRuneXp)) {
          throw new Error(
            `life-xp values=${values.join(",")} baseline=${baselineLifeXp} expected>=${baselineLifeXp + expectedRuneXp}`
          );
        }
        return true;
      }, 27_000, 500);

      const finalState = lQuery(
        "SELECT q.status AS qstatus, p.state_version FROM life_daily_quests q " +
          "JOIN life_profiles p ON p.player_uuid=q.player_uuid " +
          "WHERE q.player_uuid=? AND q.day_key=? AND q.slot=?",
        [uuid, questRow.day_key, questRow.slot]
      )[0];
      assertNoFuguLogErrors("quest claim");
      return (
        `claim OK slot=${questRow.slot} payout=${claimOutbox.business_id} gross=${claimOutbox.gross_minor} ` +
        `net=${claimOutbox.net_minor} CONFIRMED; questStatus=${finalState.qstatus}; ` +
        `runeXp+${expectedRuneXp} (30% of ${questRow.reward_xp}) in FuguCombat/players.yml`
      );
    }, 120_000);

    await ctx.step("5. 受取後も /life 応答・エラーなし", async () => {
      const lines = await collectChatBurst(bot1, "/life", 900);
      const joined = lines.join("\n");
      if (/生活職コマンドの処理に失敗しました|生活職カタログ未設定のため表示できません/.test(joined)) {
        throw new Error(`${BOT1} /life error chat: ${joined.slice(0, 400)}`);
      }
      assertNoFuguLogErrors("/life after claim");
      return `${BOT1} /life ok after claim (no FuguLife log errors)`;
    }, 30_000);
  } finally {
    try {
      if (bot1) bot1.quit("done");
    } catch {
      // ignore
    }
    try {
      if (typeof ctx.bots?.disconnect === "function") await ctx.bots.disconnect();
    } catch {
      // ignore
    }
  }
}
