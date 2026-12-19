// B-272 アクションバー仲裁基盤: 2-Bot ライブ検証（サーバー受理リースの確認）。
// 目的はクライアント画面ではなく、FuguCore 仲裁（ActionBarArbiter）のサーバー受理状態を
// 管理コマンド /fugu actionbar status で確認すること。画面表示の有無は断定しない
// （設計メモ §4.2 / L0 ActionBarStatusCommand の出力契約どおり）。
//
// 発火操作 A/B（移行後の ActionBarOutbox / 互換境界経由・周期リフレッシュなしの1回送信）:
// - A: bot1 のプレイヤーチャット `/combat mode life`
//   → fugu-combat CombatModeService.setMode が ActionBarOutbox.show("FuguCombat", ...)
//   で「生活モード」（同モード時 AQUA / 切替時 GREEN）を1回送信する。ジョブ選択不要。
// - B: bot1 の空手ダブルタップ（NoAI 牛へ use_entity を2回、850ms 以内）
//   → fugu-player-ux PetRpgService のバニラ fallback（PlayerInteractEntityEvent）で
//   performWildOrMountPetting 成功時に ActionBarOutbox.show("FuguPlayerUx", ...)
//   で「ウシを優しくなでた！ ♥」を1回送信する。チャット操作ではないため、
//   プレイヤーチャット間隔（11秒）より短いリース2秒以内に A→B の後勝ちを実証できる。
//   牛は回復のみ受け、経済・権限・他プレイヤーへの影響はない。
//
// 周期送信の抑止（混線源の排除）:
// - CompanionHudPublisher は定期 tick で FuguCore 所有のアクションバーを送り得るため、
//   両 Bot とも minecraft:register で fugu:state_s2c を登録し hasCompanionHud を真にする
//   （b261-voice-chat.mjs の fugu:voice_offer 登録と同じ手法）。
// - CombatHud は10tick毎に FuguCombat 所有を送り得るため、fugu:combat_state_s2c を
//   登録して CombatHud の tick 送信を抑止する。ペットなでなでのバニラ経路に入るため、ペット系の
//   エモートチャネルは意図的に登録しない。
//
// タイミングと権限:
// - プレイヤーチャットコマンドは 11 秒間隔（command-spam-threshold-seconds=10）を守る。
//   リース既定2秒に対する所有者・残り時間の確認は、間隔制約を受けない RCON コンソールへの
//   名前付き照会（fugu actionbar status fugubot1）で行い、期限は管理出力の残り時間から計算する。
// - プレイヤー本人からの照会は期限切れ後の権限セグメントで確認する（出力文言の同等性を確認）。
// - OP 状態は RCON op/deop で切り替える。対象は検証 Bot fugubot1 のみで、開始時の
//   ops.json 状態を記録し、終了時に戻す（外側ハーネスも ops.json を復元する）。
//   実人 OP 名・本番権限には一切触れない。
// - configSwaps は付けない（FuguCore に検証用設定キーはなく、リース既定値はコード既定2秒）。
//
// 既存回帰シナリオ（例: b245b-life-slice3）はこのシナリオに含めず、別途2回実行する運用とする。

import fs from "node:fs";
import path from "node:path";

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const BOT3 = "fugubot3";
const GHOST = "b272ghost";
const COMMAND_GAP_MS = 11_000;
const OWNER_A = "FuguCombat";
const OWNER_B = "FuguPlayerUx";
const COW_TAG = "b272petcow";
const ACTIVE_RE = /\[ActionBar\] 仲裁所有者:\s*(\S+) \/ リース:\s*(\S+) \/ 残り\s*(\d+)ms（有効）/;

export const budgetMs = 8 * 60 * 1000;

function joinPattern(name) {
  return new RegExp(`${name} joined the game|${name} がゲームに参加`);
}

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

// 本番パス（26.2 - コピー等）を拒否する。検証スロット（26.2 / slot-N 等）のみ許可。
function assertVerifyServer(serverHome) {
  if (!serverHome) throw new Error("FUGU_SERVER is not set");
  const folder = path.basename(serverHome.replace(/[\\/]+$/, ""));
  if (
    serverHome.includes("コピー") ||
    serverHome.includes("26.2 - ") ||
    !(folder === "26.2" || /^slot-[1-9]\d*$/.test(folder) || /^b238-ephemeral(?:-[a-z0-9]+)+$/i.test(folder))
  ) {
    throw new Error(`検証スロット以外のサーバーパスを拒否しました: ${serverHome}`);
  }
}

// L0 ActionBarStatusCommand の3出力文言をそのまま解釈する。
function parseActionBarStatus(text) {
  const raw = strip(text);
  const active = raw.match(ACTIVE_RE);
  if (active) {
    return { state: "ACTIVE", owner: active[1], leaseId: active[2], remainingMs: Number(active[3]), raw };
  }
  if (raw.includes("[ActionBar] 仲裁上の所有なし")) {
    return { state: "NONE", owner: null, leaseId: null, remainingMs: 0, raw };
  }
  if (raw.includes("[ActionBar] 仲裁状態を確認できません")) {
    return { state: "UNAVAILABLE", owner: null, leaseId: null, remainingMs: 0, raw };
  }
  return { state: "UNKNOWN", owner: null, leaseId: null, remainingMs: 0, raw };
}

function fmt(pos) {
  return `${Number(pos.x).toFixed(2)} ${Number(pos.y).toFixed(2)} ${Number(pos.z).toFixed(2)}`;
}

// 開始時の OP 状態（ops.json）を記録し、終了時に戻すために使う。読めなければ null。
function readBaselineOp(serverHome, name) {
  try {
    const opsPath = path.join(serverHome, "ops.json");
    if (!fs.existsSync(opsPath)) return null;
    const entries = JSON.parse(fs.readFileSync(opsPath, "utf8"));
    if (!Array.isArray(entries)) return null;
    return entries.some((entry) => entry && entry.name === name);
  } catch {
    return null;
  }
}

export async function run(ctx) {
  const serverHome = process.env.FUGU_SERVER;
  assertVerifyServer(serverHome);
  const baselineBot1Op = readBaselineOp(serverHome, BOT1);
  let bot1OppedByScenario = false;

  let bot1 = null;
  let bot2 = null;
  let platform = null;
  const heard1 = [];
  const heard2 = [];
  const lastCommandAt = new Map();

  async function rcon(command) {
    return strip(await ctx.rcon.command(command));
  }

  function attachCollector(bot, heard) {
    bot.on("messagestr", (message) => {
      const text = strip(String(message ?? ""));
      if (text) heard.push({ at: Date.now(), text });
    });
  }

  async function waitHeardSince(heard, fromIndex, predicate, timeoutMs, label) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      const hit = heard.slice(fromIndex).find((entry) => predicate(entry.text));
      if (hit) return hit.text;
      await ctx.sleep(100);
    }
    throw new Error(`チャット待ちタイムアウト: ${label}`);
  }

  async function ensureCommandGap(name) {
    const last = lastCommandAt.get(name);
    if (!last) return;
    const waitMs = COMMAND_GAP_MS - (Date.now() - last);
    if (waitMs > 0) await ctx.sleep(waitMs);
  }

  function sendChat(bot, name, text) {
    bot.chat(text);
    lastCommandAt.set(name, Date.now());
  }

  // 周期アクションバー送信元（FuguCore / FuguCombat）を抑止するチャネルを登録する。
  async function registerQuietChannels(bot) {
    bot._client.write("custom_payload", {
      channel: "minecraft:register",
      data: Buffer.from("fugu:state_s2c\0fugu:combat_state_s2c\0", "utf8"),
    });
    await ctx.sleep(1500);
  }

  async function rconStatus(name) {
    const raw = await rcon(`fugu actionbar status ${name}`);
    const parsed = parseActionBarStatus(raw);
    if (parsed.state === "UNKNOWN") {
      throw new Error(`status ${name} の出力を解釈できません: ${raw.slice(0, 300)}`);
    }
    return parsed;
  }

  async function pollStatus(name, predicate, timeoutMs, label, pollMs = 100) {
    const deadline = Date.now() + timeoutMs;
    let last = null;
    while (Date.now() <= deadline) {
      last = await rconStatus(name);
      last.polledAt = Date.now();
      if (predicate(last)) return last;
      if (Date.now() + pollMs > deadline) break;
      await ctx.sleep(pollMs);
    }
    throw new Error(
      `ステータス待ちタイムアウト: ${label} (timeout=${timeoutMs}ms) last=${JSON.stringify(last)}`
    );
  }

  function nearestCow(bot, maxDist = 6) {
    let best = null;
    let bestD = Infinity;
    for (const entity of Object.values(bot.entities || {})) {
      if (!entity || entity === bot.entity || entity.name !== "cow" || !entity.position) continue;
      const d = entity.position.distanceTo(bot.entity.position);
      if (d < bestD) {
        bestD = d;
        best = entity;
      }
    }
    return best && bestD <= maxDist ? best : null;
  }

  async function waitCow(bot, timeoutMs = 8_000) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() <= deadline) {
      const cow = nearestCow(bot);
      if (cow) return cow;
      await ctx.sleep(150);
    }
    throw new Error(`牛が ${bot.username} の近くに見つかりません (timeout=${timeoutMs}ms)`);
  }

  async function emptyHand(bot) {
    for (let hot = 0; hot <= 8; hot += 1) {
      if (!bot.inventory.slots[36 + hot]) {
        if (bot.quickBarSlot !== hot) bot.setQuickBarSlot(hot);
        await ctx.sleep(300);
        if (bot.heldItem) {
          throw new Error(`${bot.username} still holds ${bot.heldItem.name} on hotbar ${hot}`);
        }
        return hot;
      }
    }
    throw new Error(`${bot.username} has no empty hotbar slot`);
  }

  // potions.mjs / pet-gear.mjs と同じスポット探索で小さい台を作る。失敗時は物理無効化に頼るが、
  // 台が作れない場合は明確に失敗させる（牛と両 Bot の足場を確定するため）。
  async function placePlatform() {
    const spots = [
      [25000, 220, 25000],
      [25000, 180, 25000],
      [20000, 200, 20000],
    ];
    for (const [x, y, z] of spots) {
      await rcon(`tp ${BOT1} ${x} ${y} ${z}`);
      await ctx.sleep(400);
      const below = await rcon(`execute at ${BOT1} if block ~ ~-1 ~ minecraft:air`);
      const feet = await rcon(`execute at ${BOT1} if block ~ ~ ~ minecraft:air`);
      const head = await rcon(`execute at ${BOT1} if block ~ ~1 ~ minecraft:air`);
      if ([below, feet, head].every((line) => /passed/i.test(line))) {
        platform = { x1: x - 4, y: y - 1, z1: z - 4, x2: x + 4, z2: z + 4, standX: x + 0.5, standY: y, standZ: z + 0.5 };
        await rcon(
          `fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:stone`
        );
        await rcon(`tp ${BOT1} ${platform.standX} ${platform.standY} ${platform.standZ}`);
        await rcon(`tp ${BOT2} ${platform.standX + 3} ${platform.standY} ${platform.standZ}`);
        await ctx.sleep(600);
        return fmt({ x: platform.standX, y: platform.standY, z: platform.standZ });
      }
    }
    throw new Error("no clear spot for the B-272 platform");
  }

  async function removePlatform() {
    if (!platform) return;
    await rcon(
      `fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:air`
    );
    platform = null;
  }

  // 空手ダブルタップ。pet-gear.mjs の raw use_entity 記法（sneaking:false）を流用する。
  async function doubleTapCow(bot, cow) {
    await bot.lookAt(cow.position.offset(0, 0.5, 0), true);
    bot.setControlState("sneak", false);
    const tap = () => {
      bot._client.write("use_entity", {
        target: cow.id,
        hand: "main_hand",
        location: { x: 0, y: 0.5, z: 0 },
        sneaking: false,
      });
    };
    tap();
    await ctx.sleep(250);
    tap();
  }

  try {
    await ctx.step("1. プラグイン有効・両Bot参加・周期抑止・ベースライン所有なし", async () => {
      const pluginsOut = await rcon("plugins");
      for (const plugin of ["FuguCore", "FuguCombat", "FuguPlayerUx"]) {
        if (!pluginsOut.includes(plugin)) throw new Error(`${plugin} が有効ではありません: ${pluginsOut.slice(0, 400)}`);
      }
      const logWait1 = ctx.log.waitFor(joinPattern(BOT1), 90_000);
      bot1 = await ctx.bots.join(BOT1, 90_000);
      await logWait1;
      attachCollector(bot1, heard1);
      const logWait2 = ctx.log.waitFor(joinPattern(BOT2), 90_000);
      bot2 = await ctx.bots.join(BOT2, 90_000);
      await logWait2;
      attachCollector(bot2, heard2);

      await rcon(`op ${BOT1}`);
      bot1OppedByScenario = true;
      for (const name of [BOT1, BOT2]) {
        await rcon(`gamemode survival ${name}`);
        await rcon(`effect clear ${name}`);
      }
      bot1.physicsEnabled = false;
      bot2.physicsEnabled = false;
      await registerQuietChannels(bot1);
      await registerQuietChannels(bot2);

      const spot = await placePlatform();
      await rcon(`kill @e[tag=${COW_TAG}]`);
      const cowPos = { x: platform.standX + 1.5, y: platform.standY, z: platform.standZ };
      const summoned = await rcon(
        `summon minecraft:cow ${fmt(cowPos)} {NoAI:1b,NoGravity:1b,PersistenceRequired:1b,Tags:["${COW_TAG}"]}`
      );
      if (/error|unknown|incorrect|failed/i.test(summoned)) throw new Error(`summon cow: ${summoned}`);
      await waitCow(bot1);
      await rcon(`clear ${BOT1}`);
      const clearDeadline = Date.now() + 8_000;
      while (bot1.inventory.items().length > 0 && Date.now() <= clearDeadline) {
        await ctx.sleep(200);
      }
      if (bot1.inventory.items().length > 0) {
        throw new Error(`bot1 inventory not empty after clear: ${bot1.inventory.items().map((i) => i.name).join(",")}`);
      }
      const hot = await emptyHand(bot1);
      if (bot1.heldItem) throw new Error(`bot1 held item after clear: ${bot1.heldItem.name}`);

      const base1 = await pollStatus(BOT1, (s) => s.state === "NONE", 6_000, "bot1 baseline NONE", 250);
      const base2 = await rconStatus(BOT2);
      if (base2.state !== "NONE") {
        throw new Error(`bot2 baseline not NONE: ${JSON.stringify(base2)}`);
      }
      ctx.note(
        `baselineOpBot1=${baselineBot1Op} spot=${spot} cow=${fmt(cowPos)} emptyHotbar=${hot} ` +
          `base1=${base1.raw} base2=${base2.raw}`
      );
      return "FuguCore/FuguCombat/FuguPlayerUx 有効、両Bot参加、周期チャネル登録済み、両Botとも所有なし、空手・牛配置済み";
    }, 240_000);

    let statusA = null;
    let statusB = null;
    let deadlineA = 0;
    await ctx.step("2. A発火: /combat mode life → FuguCombat 所有（残りms>0）・Bot2混線なし", async () => {
      await ensureCommandGap(BOT1);
      sendChat(bot1, BOT1, "/combat mode life");
      statusA = await pollStatus(
        BOT1,
        (s) => s.state === "ACTIVE" && s.owner === OWNER_A && s.remainingMs > 0,
        3_000,
        "A owner FuguCombat",
        100
      );
      deadlineA = statusA.polledAt + statusA.remainingMs;
      const statusBot2 = await rconStatus(BOT2);
      if (statusBot2.state !== "NONE") {
        throw new Error(
          `A 発火中に Bot2 へ混線しました（Bot2 に表示されないこと）: ${JSON.stringify(statusBot2)}`
        );
      }
      const heardA = heard1.filter((e) => e.text.includes("生活モード")).length;
      ctx.note(`A heard生活モード count=${heardA} deadlineA=${deadlineA} bot2=${statusBot2.raw}`);
      return `${statusA.raw} | ${statusBot2.raw}`;
    }, 60_000);

    await ctx.step("3. B発火: 空手ダブルタップ → FuguPlayerUx へ後勝ち（A期限内・リースID変化）", async () => {
      let lastDetail = "";
      for (let attempt = 1; attempt <= 3 && !statusB; attempt += 1) {
        const cow = await waitCow(bot1);
        await doubleTapCow(bot1, cow);
        const deadline = Date.now() + 2_000;
        while (Date.now() <= deadline) {
          const now = await rconStatus(BOT1);
          now.polledAt = Date.now();
          lastDetail = JSON.stringify(now);
          if (now.state === "ACTIVE" && now.owner === OWNER_B && now.remainingMs > 0) {
            statusB = now;
            break;
          }
          if (Date.now() + 100 > deadline) break;
          await ctx.sleep(100);
        }
        if (!statusB) ctx.note(`B attempt ${attempt}: owner=${OWNER_B} 未確認 last=${lastDetail}`);
      }
      if (!statusB) {
        throw new Error(`B 発火で ${OWNER_B} 所有を確認できませんでした (attempts=3, last=${lastDetail})`);
      }
      if (statusB.leaseId === statusA.leaseId) {
        throw new Error(`B のリースIDが A と同じです（後勝ちではありません）: ${statusB.raw} / A=${statusA.raw}`);
      }
      if (!(statusB.polledAt < deadlineA)) {
        throw new Error(
          `B 確認時刻が A の期限後です（後勝ちではなく再取得の可能性があります）: ` +
            `polledAt=${statusB.polledAt} deadlineA=${deadlineA} A=${statusA.raw} B=${statusB.raw}`
        );
      }
      const heardB = heard1.filter((e) => e.text.includes("を優しくなでた")).length;
      ctx.note(`B heardなでた count=${heardB} polledAt=${statusB.polledAt} deadlineA=${deadlineA}`);
      return `${statusB.raw}（A ${statusA.raw} を期限内に置換）`;
    }, 60_000);

    await ctx.step("4. 最終受理期限の経過 → 仲裁上の所有なし", async () => {
      if (!statusB) throw new Error("内部状態がありません（ステップ3の結果が未保持）");
      const deadlineB = statusB.polledAt + statusB.remainingMs;
      const untilDeadline = deadlineB + 300 - Date.now();
      if (untilDeadline > 0) await ctx.sleep(untilDeadline);
      const expired = await pollStatus(BOT1, (s) => s.state === "NONE", 6_000, "B expiry NONE", 250);
      if (expired.state === "UNAVAILABLE") throw new Error(`期限切れ後に UNAVAILABLE: ${expired.raw}`);
      const statusBot2 = await rconStatus(BOT2);
      if (statusBot2.state !== "NONE") {
        throw new Error(`期限切れ確認時に Bot2 が NONE ではありません: ${JSON.stringify(statusBot2)}`);
      }
      ctx.note(`deadlineB=${deadlineB} expired=${expired.raw} bot2=${statusBot2.raw}`);
      return `期限（残り${statusB.remainingMs}msから計算）経過後に ${expired.raw}`;
    }, 90_000);

    await ctx.step("5. 権限付きプレイヤー照会（自身・指定対象）", async () => {
      await ensureCommandGap(BOT1);
      const fromSelf = heard1.length;
      sendChat(bot1, BOT1, "/fugu actionbar status");
      const selfLine = await waitHeardSince(
        heard1,
        fromSelf,
        (text) => text.includes("[ActionBar] 仲裁上の所有なし"),
        20_000,
        "権限付き自身照会"
      );
      await ensureCommandGap(BOT1);
      const fromNamed = heard1.length;
      sendChat(bot1, BOT1, `/fugu actionbar status ${BOT2}`);
      const namedLine = await waitHeardSince(
        heard1,
        fromNamed,
        (text) => text.includes("[ActionBar] 仲裁上の所有なし"),
        20_000,
        "権限付き指定対象照会"
      );
      return `${selfLine} | ${namedLine}`;
    }, 180_000);

    await ctx.step("6. 権限なし拒否（本人・他人）→ OP復帰", async () => {
      await rcon(`deop ${BOT1}`);
      bot1OppedByScenario = false;
      try {
        await ensureCommandGap(BOT1);
        const fromSelf = heard1.length;
        sendChat(bot1, BOT1, "/fugu actionbar status");
        const selfLine = await waitHeardSince(
          heard1,
          fromSelf,
          (text) => text.includes("権限がありません") && text.includes("fugu.actionbar.status"),
          20_000,
          "権限なし自身照会の拒否"
        );
        await ensureCommandGap(BOT1);
        const fromNamed = heard1.length;
        sendChat(bot1, BOT1, `/fugu actionbar status ${BOT2}`);
        const namedLine = await waitHeardSince(
          heard1,
          fromNamed,
          (text) => text.includes("権限がありません") && text.includes("fugu.actionbar.status"),
          20_000,
          "権限なし他人照会の拒否"
        );
        return `${selfLine} | ${namedLine}`;
      } finally {
        await rcon(`op ${BOT1}`);
        bot1OppedByScenario = true;
      }
    }, 180_000);

    await ctx.step("7. コンソール(RCON): 引数必須・名前付き・オフライン/未存在", async () => {
      const noArg = await rcon("fugu actionbar status");
      if (!noArg.includes("使い方: /fugu actionbar status [player]")) {
        throw new Error(`コンソール引数なしが使い方ではありません: ${noArg.slice(0, 300)}`);
      }
      const named = await rconStatus(BOT1);
      if (named.state !== "NONE") throw new Error(`コンソール名前付き照会が NONE ではありません: ${named.raw}`);
      const offline = await rcon(`fugu actionbar status ${BOT3}`);
      if (!offline.includes(`対象プレイヤーがオンラインでない: ${BOT3}`)) {
        throw new Error(`オフライン(${BOT3})エラーが想定外です: ${offline.slice(0, 300)}`);
      }
      const ghost = await rcon(`fugu actionbar status ${GHOST}`);
      if (!ghost.includes(`対象プレイヤーがオンラインでない: ${GHOST}`)) {
        throw new Error(`未存在(${GHOST})エラーが想定外です: ${ghost.slice(0, 300)}`);
      }
      return `${noArg} | ${named.raw} | ${offline} | ${ghost}`;
    }, 60_000);

    await ctx.step("8. プレイヤー向けオフライン確認", async () => {
      await ensureCommandGap(BOT1);
      const from = heard1.length;
      sendChat(bot1, BOT1, `/fugu actionbar status ${BOT3}`);
      const line = await waitHeardSince(
        heard1,
        from,
        (text) => text.includes(`対象プレイヤーがオンラインでない: ${BOT3}`),
        20_000,
        "プレイヤー向けオフライン"
      );
      return line;
    }, 120_000);

    await ctx.step("9. スクリーンショット（任意・チャット証跡）", async () => {
      try {
        const shot = await ctx.shot(bot1, "b272-actionbar-arbiter");
        return shot ? `shot=${path.basename(String(shot))}` : "shot なし（無効化または失敗。run.mjs 側の shotErrors を参照）";
      } catch (err) {
        ctx.note(`shot 例外: ${err.message}`);
        return "shot 例外（証跡取得のみのためステップ自体は継続）";
      }
    }, 30_000);
  } finally {
    try {
      await rcon(`kill @e[tag=${COW_TAG}]`);
    } catch (err) {
      ctx.note(`kill cow: ${err.message}`);
    }
    for (const name of [BOT1, BOT2]) {
      try {
        await rcon(`effect clear ${name}`);
        await rcon(`clear ${name}`);
      } catch (err) {
        ctx.note(`clear ${name}: ${err.message}`);
      }
    }
    try {
      await removePlatform();
    } catch (err) {
      ctx.note(`platform cleanup: ${err.message}`);
    }
    try {
      if (baselineBot1Op === true) {
        await rcon(`op ${BOT1}`);
      } else if (baselineBot1Op === false) {
        await rcon(`deop ${BOT1}`);
      } else if (bot1OppedByScenario) {
        await rcon(`deop ${BOT1}`);
      }
    } catch (err) {
      ctx.note(`restore op ${BOT1}: ${err.message}`);
    }
  }
}
