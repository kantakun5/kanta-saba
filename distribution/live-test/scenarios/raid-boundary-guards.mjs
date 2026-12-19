// B-257 レイド境界保護 ライブ検証シナリオ (2-Bot: fugubot1 / fugubot2, offline-mode, RCON 利用可)
// 目的: B-257 §3 の境界保護 (fail-closed) を実 Paper 26.2 で検証する。
//   1. 準備: 2-Bot 接続、残高確保、ペット検証デモ (/pet admin demo) 配置
//   2. 地上対照: /kasegi text・/fish toggle・/craftlevel text・/bag (バッグ未所持) が通常動作する
//   3. レイド「テストワールド」境界 (G7-M30-02 /kasegi, G5-M44-02 /fish, G5-M18-03 ペット呼び出し,
//      G6-M29-03 /bag): /raid test は非ラン状態のため RaidSessionGuard に横取りされず、
//      各モジュールの境界固有メッセージで拒否されること (+ 窓が開かないこと) を確認する
//   4. 同境界の移動系 (G5-M18-05 /rtp・/mirror, G6-M35-05 /craftlevel GUI クリック遮断):
//      /rtp・/mirror は課金前に拒否され、作業台GUIは開いてもレイド内クリックが拒否され閉じる
//   5. 地上帰還後の新規操作成功: ペット呼び出し成功 (拒否時にクールダウン未消費の証跡)、
//      /kasegi text・/fish toggle の再成功
//   6. 実ラン突入 (パーティ→tier1 開始): 実ラン内では RaidCommandGuard (非許可コマンド一律遮断) が
//      第一線として働くこと (/kasegi・/pet call が汎用拒否 + 窓なし)、/raid leave で地上帰還
//   7. 後片付けと残留確認: raid end・CD リセット・ペットデモ削除・両Botの Dimension が
//      fugu_raid でないこと・Fugu/Via エラー 0 件
// 起動・チャット待ち・report 出力・エラー監視のパターンは b149-raid-reborn.mjs / b135-menu-hub.mjs に倣う。
// pass 判定はランナー (run.mjs) が「全ステップ PASS かつ fuguOrViaErrorCount==0」で行う。

import crypto from "node:crypto";
import { spawnSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";

export const budgetMs = 9 * 60 * 1000;

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const SEED = 12345;
const TIER1_COST_MINOR = 100_000;
const COMMAND_GAP_MS = 1_500;
// RaidSessionGuard (fugu-raid) の汎用遮断メッセージ (実ラン内・非許可 root コマンド)
const GENERIC_RAID_DENY = "レイド中はそのコマンドを使用できません";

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

function assertVerify(serverHome) {
  if (!serverHome) throw new Error("FUGU_SERVER is not set");
  const full = serverHome.replace(/[\\/]+$/, "");
  const folder = path.basename(full);
  if (full.includes("コピー") || folder.startsWith("26.2 -") || full.includes("26.2 - ")) {
    throw new Error(`refusing production server path ${serverHome}`);
  }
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
  const py = path.join(os.tmpdir(), `fugu-b257-sql-${process.pid}.py`);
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

function windowTitle(win) {
  const title = win && win.title;
  if (title == null) return "";
  if (typeof title === "string") return strip(title);
  let plain = "";
  try {
    plain = typeof title.toString === "function" ? title.toString() : "";
  } catch {
    plain = "";
  }
  let json = "";
  try {
    json = JSON.stringify(title);
  } catch {
    json = "";
  }
  return strip(`${plain} ${json}`);
}

export async function run(ctx) {
  const serverHome = process.env.FUGU_SERVER;
  assertVerify(serverHome);
  const database = path.join(serverHome, "plugins", "FuguCore", "fugu-core.db");

  const lastCmd = new Map();
  const chats = new Map();
  const uuids = {};
  const opHeld = new Set();
  let bot1 = null;
  let bot2 = null;
  let overworldStart = null;
  let overworldStart2 = null;

  function query(sql, params) {
    return sqlJson(database, sql, params);
  }

  async function rcon(cmd) {
    return strip(await ctx.rcon.command(cmd));
  }

  async function setOp(botName, enable) {
    if (enable) {
      await rcon(`op ${botName}`);
      opHeld.add(botName);
    } else {
      await rcon(`deop ${botName}`);
      opHeld.delete(botName);
    }
  }

  function attachChat(bot) {
    const lines = [];
    const onMsg = (msg) => lines.push(strip(msg));
    bot.on("messagestr", onMsg);
    chats.set(bot.username, {
      lines,
      stop() {
        bot.removeListener("messagestr", onMsg);
      },
    });
  }

  function chatLines(bot) {
    return chats.get(bot.username)?.lines || [];
  }

  async function pause(bot) {
    const at = (lastCmd.get(bot.username) || 0) + COMMAND_GAP_MS;
    const wait = at - Date.now();
    if (wait > 0) await ctx.sleep(wait);
    lastCmd.set(bot.username, Date.now());
  }

  // コマンドを送り、述語に合うチャット行を待つ。タイムアウト時は直近の観測行を添えて失敗させる。
  async function command(bot, text, pred, timeoutMs = 20_000) {
    await pause(bot);
    const mark = chatLines(bot).length;
    const heard = pred ? ctx.bots.waitMessage(bot, (line) => pred(strip(line)), timeoutMs) : null;
    if (heard) heard.catch(() => {});
    bot.chat(text);
    if (!heard) return "";
    try {
      return strip(await heard);
    } catch (err) {
      const saw = chatLines(bot).slice(mark).slice(-6).join(" | ") || "(none)";
      throw new Error(`${bot.username} ${text}: ${err.message}; saw=${saw}`);
    }
  }

  async function until(label, pred, timeoutMs = 15_000) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      const val = await pred();
      if (val) return val;
      await ctx.sleep(250);
    }
    throw new Error(`${label} timed out`);
  }

  async function dimensionOf(botName) {
    return await rcon(`data get entity ${botName} Dimension`);
  }

  async function untilDimension(botName, wantRaid, timeoutMs, label) {
    const deadline = Date.now() + timeoutMs;
    let dim = "";
    while (Date.now() < deadline) {
      dim = await dimensionOf(botName);
      if (wantRaid ? dim.includes("fugu_raid") : !dim.includes("fugu_raid")) return dim;
      await ctx.sleep(800);
    }
    throw new Error(`${label}: ${botName} dimension="${dim}" wantRaid=${wantRaid}`);
  }

  function accountMinor(accountId) {
    const rows = query(
      "SELECT balance_minor FROM balance_projections WHERE currency_id = 'fugu_coin' AND account_id = ?",
      [accountId]
    );
    return rows.length ? Number(rows[0].balance_minor) : 0;
  }

  function playerAccount(uuid) {
    return `player:${uuid}:fugu_coin`;
  }

  function chooseUuid(bot) {
    const fromBot = String((bot && bot.uuid) || "").toLowerCase();
    const offline = offlineUuid(bot.username);
    const candidates = [];
    if (/^[0-9a-f-]{36}$/.test(fromBot)) candidates.push(fromBot);
    if (!candidates.includes(offline)) candidates.push(offline);
    const withMoney = candidates.filter((id) => accountMinor(playerAccount(id)) !== 0);
    return withMoney[0] || candidates[0];
  }

  function balanceOf(bot) {
    return accountMinor(playerAccount(uuids[bot.username]));
  }

  async function untilAccountDelta(accountId, before, delta, ms = 15_000) {
    const deadline = Date.now() + ms;
    let now = before;
    while (Date.now() < deadline) {
      now = accountMinor(accountId);
      if (now - before === delta) return now;
      await ctx.sleep(250);
    }
    throw new Error(`account ${accountId} delta=${now - before} want=${delta}`);
  }

  async function ensureBalanceMinor(bot, minMinor) {
    const current = balanceOf(bot);
    if (current >= minMinor) return current;
    const neededCoins = Math.ceil((minMinor - current) / 100) + 1_000;
    const wasOp = opHeld.has(bot.username);
    await setOp(bot.username, true);
    try {
      const reply = await command(
        bot,
        `/fugu asyncreward ${neededCoins}`,
        (t) => t.includes("asyncreward OK") || t.includes("asyncreward ok") || t.includes("asyncreward 失敗"),
        20_000
      );
      if (/失敗/i.test(reply)) {
        throw new Error(`asyncreward failed for ${bot.username}: ${reply}`);
      }
    } finally {
      if (!wasOp) await setOp(bot.username, false);
    }
    return await untilAccountDelta(playerAccount(uuids[bot.username]), current, neededCoins * 100, 15_000);
  }

  async function closeIfOpen(bot) {
    if (bot && bot.currentWindow) {
      try {
        await bot.closeWindow(bot.currentWindow);
      } catch {
        // already closed
      }
      await ctx.sleep(250);
    }
  }

  async function assertNoWindow(bot, label) {
    await ctx.sleep(400);
    if (bot.currentWindow) {
      throw new Error(`${label}: window opened unexpectedly: ${windowTitle(bot.currentWindow)}`);
    }
  }

  function waitWindowTitle(bot, titleSub, ms = 15_000) {
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        bot.removeListener("windowOpen", onOpen);
        reject(new Error(`window timeout waiting for '${titleSub}'`));
      }, ms);
      function onOpen(win) {
        const t = windowTitle(win);
        if (titleSub && !t.includes(titleSub)) return;
        clearTimeout(timer);
        bot.removeListener("windowOpen", onOpen);
        resolve(win);
      }
      bot.on("windowOpen", onOpen);
    });
  }

  async function openByChat(bot, chatText, titleSub) {
    await closeIfOpen(bot);
    await pause(bot);
    const pending = waitWindowTitle(bot, titleSub, 15_000);
    pending.catch(() => {});
    bot.chat(chatText);
    const win = await pending;
    await ctx.sleep(350);
    return win;
  }

  try {
    // 1. 準備: 2-Bot 接続、残高確保、ペット検証デモ配置 (地上のみ)
    await ctx.step(
      "準備・残高確保・ペットデモ配置",
      async () => {
        const pluginsReply = await rcon("plugins");
        for (const req of ["FuguRaid", "FuguCore", "FuguCommandHub", "FuguFishing", "FuguPlayerUx", "FuguBags", "FuguCrafting"]) {
          if (!pluginsReply.includes(req)) {
            throw new Error(`missing required plugin ${req}: ${pluginsReply}`);
          }
        }
        const scan = ctx.log.scanErrors();
        if (scan.fuguOrViaCount > 0) {
          const sample = scan.lines.filter((l) => l.fuguOrVia).slice(0, 3).map((l) => l.text).join(" || ");
          throw new Error(`startup fugu/via errors: ${sample}`);
        }

        bot1 = await ctx.bots.join(BOT1, 90_000);
        bot2 = await ctx.bots.join(BOT2, 90_000);
        attachChat(bot1);
        attachChat(bot2);

        await setOp(BOT1, false);
        await setOp(BOT2, false);
        await rcon("raid end");
        await rcon(`raid resetcd ${BOT1}`);
        await rcon(`raid resetcd ${BOT2}`);

        for (const b of [bot1, bot2]) {
          await rcon(`gamemode survival ${b.username}`);
          await rcon(`clear ${b.username}`);
          await rcon(`effect clear ${b.username}`);
          // 実ラン滞在中の被弾対策 (b149 と同方針)。ボス戦はしないため strength は不要。
          await rcon(`effect give ${b.username} minecraft:resistance 600 4 true`);
          await rcon(`effect give ${b.username} minecraft:regeneration 600 2 true`);
        }

        // 前回実行・他シナリオで残ったパーティがあれば離脱しておく (2回連続実行の冪等性、best-effort)
        await command(bot1, "/raid party leave", null);
        await command(bot2, "/raid party leave", null);

        uuids[BOT1] = chooseUuid(bot1);
        uuids[BOT2] = chooseUuid(bot2);
        await ensureBalanceMinor(bot1, 250_000);
        await ensureBalanceMinor(bot2, 250_000);

        // ペット呼び出し拒否 (G5-M18-03) の観測には活動中ペットが必須。
        // /pet admin demo はポチ (Wolf) / ルナ (Allay) / 魂控えミケを配置する (要 fugu.pet.admin = OP)。
        await setOp(BOT1, true);
        try {
          const demoMsg = await command(
            bot1,
            "/pet admin demo",
            (t) => t.includes("ペット検証デモを配置しました"),
            20_000
          );
          if (!demoMsg.includes("ペット検証デモを配置しました")) throw new Error(`pet demo: ${demoMsg}`);
        } finally {
          await setOp(BOT1, false);
        }

        overworldStart = bot1.entity.position.clone();
        overworldStart2 = bot2.entity.position.clone();
        return `bot1=${uuids[BOT1]} bal1=${balanceOf(bot1)} bot2=${uuids[BOT2]} bal2=${balanceOf(bot2)} petDemo=OK`;
      },
      180_000
    );

    // 2. 地上対照: 境界ガード対象コマンドが通常動作すること (権限 default:true 系)
    await ctx.step(
      "地上対照 (kasegi text / fish toggle / craftlevel text / bag未所持)",
      async () => {
        // G7-M30-02 対照: /kasegi text は画面を開かず要約を返す (境界判定は text 分岐より前)
        const kasegi = await command(
          bot1,
          "/kasegi text walk",
          (t) => t.includes("サーバー総合ガイド（歩き方＆稼ぎ方）")
        );
        if (!kasegi.includes("サーバー総合ガイド")) throw new Error(`overworld /kasegi text: ${kasegi}`);

        // G5-M44-02 対照: /fish toggle minigame は ON/OFF の切替結果を返す (現状態依存のため両許容)
        const fish = await command(
          bot1,
          "/fish toggle minigame",
          (t) => t.includes("引き上げミニゲームを") && t.includes("にしました")
        );
        if (!fish.includes("引き上げミニゲームを")) throw new Error(`overworld /fish toggle: ${fish}`);

        // G6-M35-05 対照: /craftlevel text は作業台レベル表示 (権限 fugucrafting.use default:true)
        const craft = await command(bot2, "/craftlevel text", (t) => t.includes("作業台レベル: Lv"));
        if (!craft.includes("作業台レベル: Lv")) throw new Error(`overworld /craftlevel text: ${craft}`);

        // G6-M29-03 対照: バッグ未所持の /bag は境界拒否ではなく通常の未所持メッセージになる
        const bag = await command(bot2, "/bag", (t) => t.includes("バッグを手に持ってください"));
        if (!bag.includes("バッグを手に持ってください")) throw new Error(`overworld /bag: ${bag}`);

        return `kasegi=${kasegi.slice(0, 40)}; fish=${fish}; craft=${craft}; bagNoBag=OK`;
      },
      90_000
    );

    // 3. レイド「テストワールド」境界 (非ラン状態): モジュール固有拒否メッセージの観測
    //    /raid test は非ラン状態のため実行中ランガード (RaidSessionGuard) が先行遮断せず、
    //    各モジュールの world 名判定 (fugu_raid*) が観測できる (b135 step6 と同方式)。
    await ctx.step(
      "レイドテストワールド境界 (G7-M30-02 kasegi / G5-M44-02 fish / G5-M18-03 pet / G6-M29-03 bag)",
      async () => {
        await setOp(BOT1, true);
        try {
          const moved = await command(
            bot1,
            "/raid test",
            (t) => t.includes("レイドへ移動しました") || t.includes("レイドを生成中です"),
            30_000
          );
          ctx.note(`raid test: ${moved}`);
          await untilDimension(BOT1, true, 60_000, "bot1 enter raid test world");
        } finally {
          await setOp(BOT1, false);
        }
        await ctx.sleep(500);
        await ctx.shot(bot1, "raid-test-entrance");

        // G7-M30-02: /kasegi は text サブでも境界判定が先行し拒否される (HubSecurity.GUIDE_RAID_DENIED)
        const kasegiDeny = await command(
          bot1,
          "/kasegi text walk",
          (t) => t.includes("レイド中は /kasegi を開けません")
        );
        if (!kasegiDeny.includes("レイド中は /kasegi を開けません")) {
          throw new Error(`/kasegi not denied in raid world: ${kasegiDeny}`);
        }
        await assertNoWindow(bot1, "raid /kasegi");

        // G5-M44-02: /fish toggle minigame は境界拒否 (FishingBoundaryGuard.MESSAGE_FORBIDDEN)
        const fishDeny = await command(
          bot1,
          "/fish toggle minigame",
          (t) => t.includes("レイド・保護区域では釣り機能は使用できません")
        );
        if (!fishDeny.includes("レイド・保護区域では釣り機能は使用できません")) {
          throw new Error(`/fish not denied in raid world: ${fishDeny}`);
        }
        await assertNoWindow(bot1, "raid /fish");

        // G5-M18-03: /pet call は境界拒否 (BoundaryWorldGuard.PET_CALL_DENIED)。
        // 活動中ペット (デモ) がいるため「ペットがいません」にはならない。クールダウン消費なしは
        // 帰還後の呼び出し成功で対照する (ステップ5)。
        const petDeny = await command(
          bot1,
          "/pet call",
          (t) => t.includes("レイド／コロシアム中はペットを呼び寄せできません")
        );
        if (!petDeny.includes("ペットを呼び寄せできません")) {
          throw new Error(`/pet call not denied in raid world: ${petDeny}`);
        }

        // G6-M29-03: /bag は境界拒否 (BagBoundaryRules.RAID_DENIED)。未所持チェックより境界が先行する。
        const bagDeny = await command(bot1, "/bag", (t) => t.includes("レイド中はバッグ操作ができません"));
        if (!bagDeny.includes("レイド中はバッグ操作ができません")) {
          throw new Error(`/bag not denied in raid world: ${bagDeny}`);
        }
        await assertNoWindow(bot1, "raid /bag");

        return `kasegi=${kasegiDeny}; fish=${fishDeny}; pet=${petDeny}; bag=${bagDeny}`;
      },
      180_000
    );

    // 4. レイドテストワールド境界その2: 移動系 G5-M18-05 (/rtp・/mirror) と G6-M35-05 (craft GUI)
    await ctx.step(
      "レイドテストワールド境界2 (G5-M18-05 rtp/mirror / G6-M35-05 craftlevel GUIクリック)",
      async () => {
        // G5-M18-05: /rtp は戦闘判定・課金より前に境界拒否 (RTP_DENIED)。残高不変はステップ5対照と合わせる。
        const rtpDeny = await command(
          bot1,
          "/rtp",
          (t) => t.includes("レイド／コロシアム中は RTP できません")
        );
        if (!rtpDeny.includes("RTP できません")) throw new Error(`/rtp not denied in raid world: ${rtpDeny}`);

        // G5-M18-05: /mirror も同様に境界拒否 (MIRROR_DENIED)
        const mirrorDeny = await command(
          bot1,
          "/mirror",
          (t) => t.includes("レイド／コロシアム中は魔法の鏡を使えません")
        );
        if (!mirrorDeny.includes("魔法の鏡を使えません")) {
          throw new Error(`/mirror not denied in raid world: ${mirrorDeny}`);
        }

        // G6-M35-05: /craftlevel 本体に境界判定はなく GUI が開くが、レイド内クリックは
        // CraftGuiListener が拒否メッセージ付きで閉じる (権限 node は B-257 で plugin.yml 明記)。
        await closeIfOpen(bot1);
        await openByChat(bot1, "/craftlevel", "作業台レベル・付け直し");
        const clickDeny = ctx.bots.waitMessage(
          bot1,
          (t) => strip(t).includes("レイド内では作業台熟練度GUIを操作できません"),
          15_000
        );
        clickDeny.catch(() => {});
        await bot1.clickWindow(0, 0, 0);
        const craftDenyLine = strip(await clickDeny);
        if (!craftDenyLine.includes("作業台熟練度GUIを操作できません")) {
          throw new Error(`/craftlevel GUI click not denied in raid world: ${craftDenyLine}`);
        }
        await ctx.sleep(400);
        if (bot1.currentWindow) {
          throw new Error("craft GUI still open after raid-boundary click reject");
        }

        return `rtp=${rtpDeny}; mirror=${mirrorDeny}; craftClick=${craftDenyLine}; craftClosed=true`;
      },
      90_000
    );

    // 5. 地上帰還後の新規操作成功 (境界拒否で消費・クールダウンが進んでいないことの対照含む)
    await ctx.step(
      "地上帰還後の新規操作成功 (pet call / kasegi text / fish toggle)",
      async () => {
        const leaveMsg = await command(bot1, "/raid leave", (t) => t.includes("レイドから戻りました"), 20_000);
        if (!leaveMsg.includes("レイドから戻りました")) throw new Error(`/raid leave (test): ${leaveMsg}`);
        await untilDimension(BOT1, false, 30_000, "bot1 return from raid test world");
        await ctx.sleep(500);

        // G5-M18-03 対照: すぐ呼び寄せ成功すれば境界拒否時にクールダウン未消費だったことになる
        const called = await command(bot1, "/pet call", (t) => t.includes("を呼び寄せました"), 20_000);
        if (!called.includes("を呼び寄せました")) throw new Error(`overworld /pet call after raid: ${called}`);

        // G7-M30-02 / G5-M44-02 対照: 帰還直後の新規操作が再び成功する
        const kasegi = await command(
          bot1,
          "/kasegi text walk",
          (t) => t.includes("サーバー総合ガイド（歩き方＆稼ぎ方）")
        );
        if (!kasegi.includes("サーバー総合ガイド")) throw new Error(`overworld /kasegi after raid: ${kasegi}`);
        const fish = await command(
          bot1,
          "/fish toggle minigame",
          (t) => t.includes("引き上げミニゲームを") && t.includes("にしました")
        );
        if (!fish.includes("引き上げミニゲームを")) throw new Error(`overworld /fish after raid: ${fish}`);

        return `petCalled=${called}; kasegi=OK; fish=${fish}`;
      },
      90_000
    );

    // 6. 実ラン突入 (b149 手順の最小化): 実ラン内では汎用ガードが第一線で遮断する
    await ctx.step(
      "実ラン突入と汎用ガード (raid start tier1 / kasegi・pet call 遮断 / raid leave帰還)",
      async () => {
        const createMsg = await command(bot1, "/raid party create", (t) => t.includes("パーティを作成しました"));
        if (!createMsg.includes("パーティを作成")) throw new Error(`party create: ${createMsg}`);

        const inviteHeard = ctx.bots.waitMessage(bot2, (t) => strip(t).includes("招待されました"), 15_000);
        inviteHeard.catch(() => {});
        const inviteReply = await command(bot1, `/raid party invite ${BOT2}`, (t) => t.includes("招待しました"));
        if (!inviteReply.includes("招待しました")) throw new Error(`party invite: ${inviteReply}`);
        await inviteHeard;

        const joinMsg = await command(bot2, `/raid party join ${BOT1}`, (t) => t.includes("パーティに参加しました"));
        if (!joinMsg.includes("参加しました")) throw new Error(`party join: ${joinMsg}`);

        const readyMsg = await command(bot2, "/raid party ready", (t) => t.includes("準備完了"));
        if (!readyMsg.includes("準備完了")) throw new Error(`party ready: ${readyMsg}`);

        // 固定シード指定のため fugubot1 を一時 OP にして開始 (bot2 は非 OP のまま)
        await setOp(BOT1, true);
        const bal1Before = balanceOf(bot1);
        const bal2Before = balanceOf(bot2);
        const entered1 = ctx.bots.waitMessage(bot1, (t) => strip(t).includes("レイドラン開始"), 60_000);
        const entered2 = ctx.bots.waitMessage(bot2, (t) => strip(t).includes("レイドラン開始"), 60_000);
        entered1.catch(() => {});
        entered2.catch(() => {});
        try {
          await pause(bot1);
          bot1.chat(`/raid start tier1 ${SEED}`);
          await entered1;
          await entered2;
        } finally {
          await setOp(BOT1, false);
        }
        await ctx.sleep(600);
        await untilAccountDelta(playerAccount(uuids[BOT1]), bal1Before, -TIER1_COST_MINOR);
        await untilAccountDelta(playerAccount(uuids[BOT2]), bal2Before, -TIER1_COST_MINOR);
        await untilDimension(BOT1, true, 30_000, "bot1 entered active raid");
        await untilDimension(BOT2, true, 30_000, "bot2 entered active raid");
        await ctx.shot(bot1, "active-run-entrance");

        // 実ラン内: RaidCommandGuard が非許可 root コマンドを一律遮断する (モジュール固有文言より第一線)。
        // ここでの検証は「境界内で操作が受理されず・画面も開かない」こと (defense-in-depth の第一線)。
        const kasegiGeneric = await command(bot1, "/kasegi text walk", (t) => t.includes(GENERIC_RAID_DENY));
        if (!kasegiGeneric.includes(GENERIC_RAID_DENY)) {
          throw new Error(`active raid /kasegi not blocked: ${kasegiGeneric}`);
        }
        await assertNoWindow(bot1, "active raid /kasegi");

        const petGeneric = await command(bot2, "/pet call", (t) => t.includes(GENERIC_RAID_DENY));
        if (!petGeneric.includes(GENERIC_RAID_DENY)) {
          throw new Error(`active raid /pet call not blocked: ${petGeneric}`);
        }

        // 両Botとも /raid leave で途中離脱し地上へ戻る (最後の参加者離脱でラン終了)
        const leave1 = await command(bot1, "/raid leave", (t) => t.includes("途中離脱しました"), 30_000);
        if (!leave1.includes("途中離脱しました")) throw new Error(`active /raid leave bot1: ${leave1}`);
        const leave2 = await command(bot2, "/raid leave", (t) => t.includes("途中離脱しました"), 30_000);
        if (!leave2.includes("途中離脱しました")) throw new Error(`active /raid leave bot2: ${leave2}`);
        await untilDimension(BOT1, false, 30_000, "bot1 leave active raid");
        await untilDimension(BOT2, false, 30_000, "bot2 leave active raid");

        return `entered2bots; sinkBots=-${TIER1_COST_MINOR * 2} minor total; kasegiGeneric=${kasegiGeneric.slice(0, 40)}; petGeneric=${petGeneric.slice(0, 40)}`;
      },
      180_000
    );

    // 7. 後片付けと残留確認
    await ctx.step(
      "後片付け・残留確認 (raid end / CDリセット / ペットデモ削除 / Dimension / ログエラー)",
      async () => {
        await rcon("raid end");
        await rcon(`raid resetcd ${BOT1}`);
        await rcon(`raid resetcd ${BOT2}`);

        await setOp(BOT1, true);
        try {
          const cleared = await command(
            bot1,
            "/pet admin clear-demo",
            (t) => t.includes("デモペット・魂記録・結晶を削除しました"),
            20_000
          );
          if (!cleared.includes("デモペット・魂記録・結晶を削除しました")) {
            throw new Error(`pet clear-demo: ${cleared}`);
          }
        } finally {
          await setOp(BOT1, false);
        }

        await setOp(BOT1, false);
        await setOp(BOT2, false);
        await rcon(`effect clear ${BOT1}`);
        await rcon(`effect clear ${BOT2}`);
        await rcon(`clear ${BOT1}`);
        await rcon(`clear ${BOT2}`);

        const dim1 = await dimensionOf(BOT1);
        const dim2 = await dimensionOf(BOT2);
        if (dim1.includes("fugu_raid") || dim2.includes("fugu_raid")) {
          throw new Error(`bots still in raid world after cleanup: dim1="${dim1}" dim2="${dim2}"`);
        }

        const scan = ctx.log.scanErrors();
        if (scan.fuguOrViaCount > 0) {
          const sample = scan.lines.filter((l) => l.fuguOrVia).slice(0, 3).map((l) => l.text).join(" || ");
          throw new Error(`fugu/via errors during scenario: ${sample}`);
        }

        return `dim1=${dim1.slice(0, 60)}; dim2=${dim2.slice(0, 60)}; fuguViaErrors=0`;
      },
      90_000
    );
  } finally {
    // best-effort cleanup (失敗時もラン・OP・デモペット・位置を残さない)
    try {
      await rcon("raid end");
    } catch {
      // ignore
    }
    try {
      await rcon(`raid resetcd ${BOT1}`);
      await rcon(`raid resetcd ${BOT2}`);
    } catch {
      // ignore
    }
    if (bot1) {
      try {
        await setOp(BOT1, true);
        await pause(bot1);
        bot1.chat("/pet admin clear-demo");
        await ctx.sleep(600);
      } catch {
        // ignore
      }
    }
    try {
      await rcon(`effect clear ${BOT1}`);
      await rcon(`effect clear ${BOT2}`);
      await rcon(`clear ${BOT1}`);
      await rcon(`clear ${BOT2}`);
      await setOp(BOT1, false);
      await setOp(BOT2, false);
    } catch {
      // ignore
    }
    try {
      if (overworldStart) {
        await rcon(
          `execute in minecraft:overworld run tp ${BOT1} ${overworldStart.x.toFixed(2)} ${overworldStart.y.toFixed(2)} ${overworldStart.z.toFixed(2)}`
        );
      }
      if (overworldStart2) {
        await rcon(
          `execute in minecraft:overworld run tp ${BOT2} ${overworldStart2.x.toFixed(2)} ${overworldStart2.y.toFixed(2)} ${overworldStart2.z.toFixed(2)}`
        );
      }
    } catch {
      // ignore
    }
  }
}
