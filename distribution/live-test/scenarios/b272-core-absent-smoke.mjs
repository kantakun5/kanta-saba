// B-272 Core 非配置構成スモーク（台帳 §5 3b / パトロール D P2-2）。
// FuguCore.jar を配置しない隔離 ephemeral 構成で任意依存4モジュール
// （FuguRaid / FuguPotions / FuguLounge / FuguMobBridge）が enable し、
// 各 <Plugin>ActionBarCompat の直接 one-shot 経路（player.sendActionBar）で
// 非空アクションバーを 1 回以上受信すること、空/空白パケット 0 件を確認する。
// Bot は fugubot1 のみ。実人 OP・本番には一切触れない（参加先は呼び出し側が
// 検証用 ephemeral に限定し、本シナリオでもサーバーパスを検査する）。
//
// 各モジュールの最小トリガー（コード根拠）:
// - FuguMobBridge: CrazyPackSpawner.tick()
//   （fugu-mob-bridge/.../CrazyPackSpawner.java:125-185）。隔離構成では
//   pack-spawn.enabled=true / min-players=1 / check-interval-seconds=15
//   （コード側 clamp Math.max(15,...): MobBridgeConfig.java:151）/ cooldown-seconds=30
//   （clamp Math.max(30,...):152）に調整し、survival の bot1 がクラスタ条件を満たす。
//   announce 時の「イカれの群れが近づいてくる…（N体）」をパケットで受ける
//   （MobActionBarCompat.show: CrazyPackSpawner.java:171）。
// - FuguPotions: RCON `fugupotion give fugubot1 ore_sonar 1` → 装備して飲む。
//   飲用後の tick で applyOreSonar が呼ばれ（PotionSpecialEffects.java:369-379）、
//   結果文言「鉱脈ソナー：…」を PotionsActionBarCompat.show で送る（683/694行）。
//   失敗時の代替: decoy_clone を飲み、効果切れ「幻影デコイが切れた」を受ける
//   （PotionService.java:441、PotionTexts.java:233。隔離 config で duration 10 秒）。
// - FuguLounge: RCON `lounge admin give fugubot1 roulette`（管理者付与。Core 経済を
//   経由しない: LoungeCommand.java:2066-2119）で設置アイテムを受け、block_place で
//   ルーレットテーブルを設置し、視線を合わせると RouletteManager.tickAimHudForPlayers
//   （RouletteManager.java:1281-1414）が LoungeActionBarCompat.show で案内を送る。
//   代替: interaction エンティティへの use_entity（着席案内: 763-770行）。
// - FuguRaid: OP で `/raid test 12345`（RaidCommand.java:243-262 →
//   RaidWorldService.join:401-479。ラン開始や課金なしで生成ワールドへ移動）→
//   `/raid map` から 1F 上昇エレベーター座標を取得し、TP してリフト盤を
//   右クリック（activateBlock）。RaidLiftService.onPlayerInteract
//   （RaidLiftService.java:333-398）が課金なしで開始すれば即時に
//   sendChargingFeedback の Compat 表示（502-511行）を、開始失敗でも
//   「リフト盤に近づいて右クリックしてください」（388行）を送る。
//
// 失敗の扱い: run.mjs の ctx.step は例外でシナリオ全体が止まるため、
// 各モジュールの失敗は step 内で記録（results）に留めて継続し、
// 最終ステップでまとめて明示的に FAIL させる（隠さない）。
// enable 判定は RCON `plugins` 出力（Paper が実際に有効化した一覧）を正とし、
// 起動ログの "<Plugin> enabled" 行と NoClassDefFoundError 等の有無を証跡に残す。

import fs from "node:fs";
import path from "node:path";

const BOT1 = "fugubot1";
const COMMAND_GAP_MS = 11_000;
const RAID_SEED = "12345";
const MODULES = ["FuguRaid", "FuguPotions", "FuguLounge", "FuguMobBridge"];
const MOB_RE = /イカれの群れが近づいてくる/;
const POTIONS_RE = /鉱脈ソナー/;
const POTIONS_FALLBACK_RE = /幻影デコイが切れた/;
const LOUNGE_RE = /チップ:|ホイール|ラシャ|テーブル設定|着席しました|ルーレット回転中/;
const RAID_RE = /リフト|へ上昇|へ下降|上階へ|下階へ/;

// ステップ timeout 合計（180+150+120+240+420+60=1170秒）＋後始末を見込んだ 22 分。
export const budgetMs = 22 * 60 * 1000;

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

// 本番パスを拒否し、検証スロット／本シナリオ用 ephemeral（%TEMP% 配下の
// b272-core-absent-smoke）のみ許可する。
function assertVerifyServer(serverHome) {
  if (!serverHome) throw new Error("FUGU_SERVER is not set");
  const folder = path.basename(serverHome.replace(/[\\/]+$/, ""));
  if (
    serverHome.includes("コピー") ||
    serverHome.includes("26.2 - ") ||
    !(
      folder === "26.2" ||
      folder === "b272-core-absent-smoke" ||
      /^slot-[1-9]\d*$/.test(folder) ||
      /^b238-ephemeral(?:-[a-z0-9]+)+$/.test(folder)
    )
  ) {
    throw new Error(`検証スロット以外のサーバーパスを拒否しました: ${serverHome}`);
  }
}

// アクションバーパケット本文（Chat コンポーネント）の平文抽出。b272-actionbar-arbiter.mjs 流用。
function extractComponentText(node) {
  if (node == null) return "";
  if (typeof node === "string") return node;
  if (typeof node === "number" || typeof node === "boolean") return String(node);
  if (Array.isArray(node)) return node.map(extractComponentText).join("");
  if (typeof node === "object") {
    if (typeof node.type === "string" && "value" in node && !("text" in node) && !("extra" in node)) {
      return extractComponentText(node.value);
    }
    if (typeof node.toString === "function" && node.toString !== Object.prototype.toString) {
      const s = node.toString();
      if (s && s !== "[object Object]") return s;
    }
    let out = "";
    if ("text" in node) out += extractComponentText(node.text);
    if ("" in node) out += extractComponentText(node[""]);
    if ("translate" in node && !out) out += extractComponentText(node.translate);
    if ("with" in node) out += extractComponentText(node.with);
    if ("extra" in node) out += extractComponentText(node.extra);
    if (out) return out;
    try {
      return JSON.stringify(node);
    } catch {
      return "";
    }
  }
  return "";
}

function isBlankActionBarText(text) {
  return !/\S/.test(String(text ?? ""));
}

export async function run(ctx) {
  const serverHome = process.env.FUGU_SERVER;
  assertVerifyServer(serverHome);
  const baselineBot1Op = (() => {
    try {
      const ops = JSON.parse(fs.readFileSync(path.join(serverHome, "ops.json"), "utf8"));
      return Array.isArray(ops) ? ops.some((e) => e && e.name === BOT1) : null;
    } catch {
      return null;
    }
  })();

  const results = {};
  for (const name of MODULES) {
    results[name] = {
      jarPresent: null,
      enabledByPlugins: null,
      enabledByLog: null,
      actionBarHit: null,
      emptyInWindow: null,
      pass: false,
      detail: "",
    };
  }

  let bot = null;
  let platform = null;
  let placeSeq = 1;
  let bot1OppedByScenario = false;
  const heard = [];
  const actionBarPackets = [];
  const lastCommandAt = new Map();

  async function rcon(command) {
    return strip(await ctx.rcon.command(command));
  }

  function attachCollector() {
    bot.on("messagestr", (message) => {
      const text = strip(String(message ?? ""));
      if (text) heard.push({ at: Date.now(), text });
    });
  }

  // clientbound アクションバーパケット採取（b272-actionbar-arbiter.mjs の
  // attachActionBarCollector を流用: set_action_bar_text / action_bar / bot "actionBar"
  // の3経路を同文250ms重複抑止で1本化する）。
  function attachActionBarCollector() {
    const push = (raw) => {
      try {
        const text = strip(extractComponentText(raw)).slice(0, 300);
        const now = Date.now();
        for (let i = actionBarPackets.length - 1; i >= 0; i -= 1) {
          if (now - actionBarPackets[i].at >= 250) break;
          if (actionBarPackets[i].text === text) return;
        }
        actionBarPackets.push({ at: now, text });
      } catch {
        // ignore malformed action_bar packet
      }
    };
    const onRaw = (pkt) => push(pkt?.text ?? pkt);
    for (const name of ["set_action_bar_text", "action_bar"]) {
      try {
        bot._client?.on(name, onRaw);
      } catch {
        // raw リスナが付けられなくても bot "actionBar" 側で採取する
      }
    }
    bot.on("actionBar", (chat) => push(chat));
  }

  function summarizeWindow(fromIndex, regex) {
    const slice = actionBarPackets.slice(fromIndex);
    const hit = regex ? (slice.find((e) => regex.test(e.text) && !isBlankActionBarText(e.text)) ?? null) : null;
    const nonEmpty = slice.filter((e) => !isBlankActionBarText(e.text)).length;
    return {
      count: slice.length,
      nonEmpty,
      empty: slice.length - nonEmpty,
      hit,
      lastText: slice.length ? slice[slice.length - 1].text : null,
    };
  }

  async function waitActionBar(fromIndex, regex, timeoutMs) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() <= deadline) {
      const hit = actionBarPackets.slice(fromIndex).find((e) => regex.test(e.text) && !isBlankActionBarText(e.text));
      if (hit) return hit;
      await ctx.sleep(100);
    }
    return null;
  }

  async function waitHeard(fromIndex, regex, timeoutMs) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      const hit = heard.slice(fromIndex).find((e) => regex.test(e.text));
      if (hit) return hit;
      await ctx.sleep(150);
    }
    return null;
  }

  async function ensureCommandGap() {
    const last = lastCommandAt.get(BOT1);
    if (!last) return;
    const waitMs = COMMAND_GAP_MS - (Date.now() - last);
    if (waitMs > 0) await ctx.sleep(waitMs);
  }

  function sendChat(text) {
    bot.chat(text);
    lastCommandAt.set(BOT1, Date.now());
  }

  function vec(x, y, z) {
    const Sample = bot.entity.position.constructor;
    return new Sample(x, y, z);
  }

  async function until(label, fn, timeoutMs = 8_000, intervalMs = 150) {
    const started = Date.now();
    let lastErr = null;
    while (Date.now() - started < timeoutMs) {
      try {
        const res = await fn();
        if (res) return res;
      } catch (err) {
        lastErr = err;
      }
      await ctx.sleep(intervalMs);
    }
    throw new Error(`timeout waiting for ${label}${lastErr ? `: ${lastErr.message}` : ""}`);
  }

  function countItem(name) {
    return bot.inventory
      .items()
      .filter((i) => i && i.name === name)
      .reduce((sum, i) => sum + i.count, 0);
  }

  async function waitItem(name, timeoutMs = 8_000) {
    return until(`item ${name}`, () => bot.inventory.items().find((i) => i && i.name === name) || null, timeoutMs, 100);
  }

  async function equipHotbar(itemName) {
    const item = await waitItem(itemName);
    if (item.slot >= 36 && item.slot <= 44) {
      bot.setQuickBarSlot(item.slot - 36);
    } else {
      await bot.equip(item, "hand");
    }
    await ctx.sleep(350);
    if (!bot.heldItem || bot.heldItem.name !== itemName) {
      const racing = bot.inventory.items().find((i) => i && i.name === itemName) || item;
      await bot.equip(racing, "hand");
      await ctx.sleep(350);
    }
    return bot.inventory.items().find((i) => i && i.name === itemName) || item;
  }

  async function untilNear(x, y, z, tol = 3.5, timeoutMs = 15_000, label = "tp arrival") {
    return until(
      label,
      () => {
        const p = bot.entity?.position;
        return p && Math.hypot(p.x - x, p.y - y, p.z - z) < tol ? p : null;
      },
      timeoutMs,
      150
    );
  }

  async function tpOverworld(x, y, z, yaw, pitch) {
    const cmd = yaw === undefined ? `tp ${BOT1} ${x} ${y} ${z}` : `tp ${BOT1} ${x} ${y} ${z} ${yaw} ${pitch}`;
    await rcon(cmd);
    await untilNear(x, y, z, 3.5, 15_000, `tp overworld ${x},${y},${z}`);
    await ctx.sleep(300);
  }

  // 65x65 の大台（MobBridge のスポーン半径12-16mが台上に収まる大きさ）。
  // potions.mjs / b272-actionbar-arbiter.mjs のスポット探索を流用する。
  async function placePlatform() {
    const spots = [
      [25000, 180, 25000],
      [25000, 220, 25000],
      [20000, 200, 20000],
    ];
    for (const [x, y, z] of spots) {
      await rcon(`tp ${BOT1} ${x} ${y} ${z}`);
      await ctx.sleep(400);
      const below = await rcon(`execute at ${BOT1} if block ~ ~-1 ~ minecraft:air`);
      const feet = await rcon(`execute at ${BOT1} if block ~ ~ ~ minecraft:air`);
      const head = await rcon(`execute at ${BOT1} if block ~ ~1 ~ minecraft:air`);
      if ([below, feet, head].every((line) => /passed/i.test(line))) {
        platform = {
          x1: x - 32,
          y: y - 1,
          z1: z - 32,
          x2: x + 32,
          z2: z + 32,
          cx: x,
          cz: z,
          standY: y,
          standX: x + 0.5,
          standZ: z + 0.5,
        };
        await rcon(`fill ${platform.x1} ${platform.y} ${platform.z1} ${platform.x2} ${platform.y} ${platform.z2} minecraft:stone`);
        await rcon(`fill ${platform.x1} ${y} ${platform.z1} ${platform.x2} ${y + 4} ${platform.z2} minecraft:air`);
        await rcon(`tp ${BOT1} ${platform.standX} ${platform.standY} ${platform.standZ}`);
        await ctx.sleep(600);
        return `${platform.standX} ${platform.standY} ${platform.standZ}`;
      }
    }
    throw new Error("no clear spot for the B-272 core-absent platform");
  }

  async function removePlatform() {
    if (!platform) return;
    await rcon(`fill ${platform.x1} ${platform.y - 1} ${platform.z1} ${platform.x2} ${platform.standY + 4} ${platform.z2} minecraft:air`);
    platform = null;
  }

  function recordModule(name, patch) {
    Object.assign(results[name], patch);
    ctx.note(`${name}: ${JSON.stringify(results[name])}`);
  }

  function summarizeModules() {
    return MODULES.map((name) => {
      const r = results[name];
      const hitText = r.actionBarHit ? `${r.actionBarHit.text} @${new Date(r.actionBarHit.at).toISOString()}` : "なし";
      return (
        `${name}[jar=${r.jarPresent} enabled(plugins)=${r.enabledByPlugins} enabled(log)=${r.enabledByLog} ` +
        `actionBar=${hitText} emptyInWindow=${r.emptyInWindow} pass=${r.pass}] ${r.detail}`
      );
    }).join(" | ");
  }

  function finishModule(name, fromIndex, regex, detail) {
    const summary = summarizeWindow(fromIndex, regex);
    const pass = Boolean(summary.hit) && summary.empty === 0;
    recordModule(name, {
      actionBarHit: summary.hit,
      emptyInWindow: summary.empty,
      pass,
      detail: `${detail} windowCount=${summary.count} nonEmpty=${summary.nonEmpty} lastText=${summary.lastText}`,
    });
    return pass;
  }

  try {
    await ctx.step("1. 前提確認: FuguCore不在・各プラグインenable・bot参加・台設置", async () => {
      const pluginsDir = path.join(serverHome, "plugins");
      const jarNames = fs.existsSync(pluginsDir)
        ? fs.readdirSync(pluginsDir).filter((f) => /\.jar$/i.test(f)).sort()
        : [];
      const coreJar = jarNames.find((f) => /FuguCore/i.test(f)) || null;
      for (const name of MODULES) {
        results[name].jarPresent = jarNames.some((f) => f.toLowerCase().startsWith(name.toLowerCase()));
      }
      const pluginsOut = await rcon("plugins");
      const logText = ctx.log.textSince(0);
      const linkageLines = logText
        .split(/\r?\n/)
        .filter((line) => /NoClassDefFoundError|ClassNotFoundException|NoSuchMethodError/.test(line))
        .slice(0, 6)
        .map((line) => line.trim().slice(0, 300));
      for (const name of MODULES) {
        results[name].enabledByPlugins = pluginsOut.includes(name);
        results[name].enabledByLog = new RegExp(`${name} enabled`).test(logText);
      }
      ctx.note(
        `pluginsDir jars=[${jarNames.join(",")}] coreJar=${coreJar} pluginsOut=${pluginsOut.slice(0, 400)} ` +
          `linkageErrorLines=${JSON.stringify(linkageLines)}`
      );
      if (coreJar || pluginsOut.includes("FuguCore")) {
        throw new Error(
          `FuguCore が存在します（構成エラー）: coreJar=${coreJar} pluginsOut=${pluginsOut.slice(0, 400)}`
        );
      }

      bot = await ctx.bots.join(BOT1, 90_000);
      attachCollector();
      attachActionBarCollector();
      await rcon(`op ${BOT1}`);
      bot1OppedByScenario = true;
      await rcon(`gamemode survival ${BOT1}`);
      await rcon(`effect clear ${BOT1}`);
      await rcon(`clear ${BOT1}`);
      bot.physicsEnabled = false;
      const spot = await placePlatform();
      await rcon(`effect give ${BOT1} minecraft:resistance 1200 4 true`);
      ctx.note(`baselineBot1Op=${baselineBot1Op} spot=${spot} jars=${jarNames.join(",")}`);
      return `FuguCore不在確認 / jars=${jarNames.length}種 / ${summarizeModules()} / spot=${spot}`;
    }, 180_000);

    await ctx.step("2. FuguMobBridge: CrazyPackSpawner 自然発生のCompat表示", async () => {
      const name = "FuguMobBridge";
      if (!results[name].enabledByPlugins) {
        recordModule(name, { pass: false, detail: "SKIP: plugins一覧に無くenableされていないため発火確認不可" });
        return "FAIL記録: FuguMobBridge 未enableのためスキップ（最終ステップでFAIL）";
      }
      try {
        await rcon(`gamemode survival ${BOT1}`);
        await rcon(`effect give ${BOT1} minecraft:resistance 600 4 true`);
        if (platform) await tpOverworld(platform.standX, platform.standY, platform.standZ);
        const mark = actionBarPackets.length;
        const hit = await waitActionBar(mark, MOB_RE, 90_000);
        await ctx.sleep(600);
        if (!hit) {
          recordModule(name, {
            actionBarHit: null,
            emptyInWindow: summarizeWindow(mark, MOB_RE).empty,
            pass: false,
            detail: `FAIL: 90秒以内に「イカれの群れが近づいてくる」アクションバー未受信 window=${JSON.stringify(summarizeWindow(mark, MOB_RE))}`,
          });
          return "FAIL記録: MobBridge Compat表示未受信（最終ステップでFAIL）";
        }
        const pass = finishModule(name, mark, MOB_RE, "CrazyPackSpawner.tick自然発生");
        return pass ? `MobBridge Compat受信: ${hit.text}` : "FAIL記録: 空パケット混入（最終ステップでFAIL）";
      } catch (err) {
        recordModule(name, { pass: false, detail: `FAIL: 例外 ${err.message}` });
        return `FAIL記録: ${err.message}（最終ステップでFAIL）`;
      }
    }, 150_000);

    await ctx.step("3. FuguPotions: ore_sonar飲用（代替: decoy_clone切れ）のCompat表示", async () => {
      const name = "FuguPotions";
      if (!results[name].enabledByPlugins) {
        recordModule(name, { pass: false, detail: "SKIP: plugins一覧に無くenableされていないため発火確認不可" });
        return "FAIL記録: FuguPotions 未enableのためスキップ（最終ステップでFAIL）";
      }
      const mark = actionBarPackets.length;
      let pathTaken = "ore_sonar";
      try {
        await rcon(`fugupotion clear ${BOT1}`);
        await rcon(`clear ${BOT1}`);
        const gave = await rcon(`fugupotion give ${BOT1} ore_sonar 1`);
        await equipHotbar("potion");
        await bot.consume();
        ctx.note(`ore_sonar give=${gave}`);
        let hit = await waitActionBar(mark, POTIONS_RE, 20_000);
        if (!hit) {
          pathTaken = "decoy_clone切れ(代替)";
          ctx.note("ore_sonar の鉱脈ソナー表示が20秒以内に無いため decoy_clone 切れ通知へ代替");
          await rcon(`fugupotion clear ${BOT1}`);
          await rcon(`clear ${BOT1}`);
          await rcon(`fugupotion give ${BOT1} decoy_clone 1`);
          await equipHotbar("potion");
          await bot.consume();
          hit = await waitActionBar(mark, POTIONS_FALLBACK_RE, 45_000);
          if (!hit) {
            recordModule(name, {
              actionBarHit: null,
              emptyInWindow: summarizeWindow(mark, POTIONS_RE).empty,
              pass: false,
              detail: `FAIL: ore_sonar/decoy(Clone切れ) ともCompat表示未受信 path=${pathTaken} window=${JSON.stringify(summarizeWindow(mark, POTIONS_RE))}`,
            });
            return "FAIL記録: Potions Compat表示未受信（最終ステップでFAIL）";
          }
        }
        await ctx.sleep(600);
        const regex = pathTaken === "ore_sonar" ? POTIONS_RE : POTIONS_FALLBACK_RE;
        const pass = finishModule(name, mark, regex, `トリガー=${pathTaken}`);
        return pass ? `Potions Compat受信: ${hit.text}` : "FAIL記録: 空パケット混入（最終ステップでFAIL）";
      } catch (err) {
        recordModule(name, { pass: false, detail: `FAIL: 例外 path=${pathTaken} ${err.message}` });
        return `FAIL記録: ${err.message}（最終ステップでFAIL）`;
      }
    }, 120_000);

    await ctx.step("4. FuguLounge: ルーレット設置＋視線Aim HUDのCompat表示", async () => {
      const name = "FuguLounge";
      if (!results[name].enabledByPlugins) {
        recordModule(name, { pass: false, detail: "SKIP: plugins一覧に無くenableされていないため発火確認不可" });
        return "FAIL記録: FuguLounge 未enableのためスキップ（最終ステップでFAIL）";
      }
      const mark = actionBarPackets.length;
      try {
        if (!platform) throw new Error("platform が無いためLounge設置不可");
        await rcon(`effect give ${BOT1} minecraft:resistance 600 4 true`);
        const giveReply = await rcon(`lounge admin give ${BOT1} roulette`);
        ctx.note(`lounge admin give reply=${giveReply}`);
        await waitItem("mangrove_slab", 10_000);

        const standY = platform.standY;
        const floorY = platform.y;
        const tx = platform.cx + 6;
        const tz = platform.cz - 8;
        const floorPos = { x: tx + 2, y: floorY, z: tz + 4 };
        const tableGuess = { x: tx + 2.5, z: tz + 4.5 };

        function interactionsNear(cx, cz, radius = 12) {
          return Object.values(bot.entities || {}).filter(
            (e) =>
              e &&
              e.name === "interaction" &&
              e.position &&
              Math.hypot(e.position.x - cx, e.position.z - cz) <= radius &&
              Math.abs(e.position.y - standY) <= 4
          );
        }

        let placed = false;
        let placeDetail = "";
        for (let attempt = 1; attempt <= 2 && !placed; attempt += 1) {
          await rcon(`tp ${BOT1} ${tx + 2.5} ${standY} ${tz + 7.2} 180 25`);
          await untilNear(tx + 2.5, standY, tz + 7.2, 3.5, 15_000, "lounge placement tp");
          const floorBlock = await until(
            "client floor block stone",
            () => {
              const b = bot.blockAt(vec(floorPos.x, floorPos.y, floorPos.z));
              return b && b.name === "stone" ? b : null;
            },
            10_000,
            150
          );
          await equipHotbar("mangrove_slab");
          await bot.lookAt(floorBlock.position.offset(0.5, 1.0, 0.5), true);
          await ctx.sleep(250);
          placeSeq += 1;
          bot._client.write("block_place", {
            hand: "main_hand",
            location: vec(floorPos.x, floorPos.y, floorPos.z),
            direction: 1,
            cursorX: 0.5,
            cursorY: 1.0,
            cursorZ: 0.5,
            insideBlock: false,
            worldBorderHit: false,
            sequence: placeSeq,
          });
          try {
            await until(
              "roulette placed (item consumed or interaction spawned)",
              () => countItem("mangrove_slab") === 0 || interactionsNear(tableGuess.x, tableGuess.z, 8).length > 0,
              6_000,
              150
            );
            placed = true;
            placeDetail = `attempt${attempt} interactions=${interactionsNear(tableGuess.x, tableGuess.z, 12).length}`;
          } catch (err) {
            placeDetail = `attempt${attempt} 設置未確認: ${err.message} held=${bot.heldItem?.name} count=${countItem("mangrove_slab")}`;
            ctx.note(`lounge placement ${placeDetail}`);
            await ctx.sleep(500);
          }
        }
        if (!placed) {
          recordModule(name, {
            actionBarHit: null,
            emptyInWindow: summarizeWindow(mark, LOUNGE_RE).empty,
            pass: false,
            detail: `FAIL: ルーレットテーブル設置を確認できませんでした ${placeDetail}`,
          });
          return "FAIL記録: Lounge設置失敗（最終ステップでFAIL）";
        }

        await ctx.sleep(800);
        const inters = interactionsNear(tableGuess.x, tableGuess.z, 12);
        let center = tableGuess;
        if (inters.length > 0) {
          center = {
            x: inters.reduce((s, e) => s + e.position.x, 0) / inters.length,
            z: inters.reduce((s, e) => s + e.position.z, 0) / inters.length,
          };
        }
        ctx.note(`lounge placed ${placeDetail} interactions=${inters.length} center=${center.x.toFixed(2)},${center.z.toFixed(2)}`);

        const stands = [
          { x: center.x, z: center.z + 2.6, lookY: standY + 1.0 },
          { x: center.x, z: center.z + 2.6, lookY: standY + 0.4 },
          { x: center.x, z: center.z + 2.6, lookY: standY + 1.6 },
          { x: center.x - 2.6, z: center.z, lookY: standY + 1.0 },
          { x: center.x + 2.6, z: center.z, lookY: standY + 1.0 },
        ];
        let hit = null;
        let aimDetail = "";
        for (const stand of stands) {
          if (hit) break;
          await tpOverworld(stand.x, standY, stand.z);
          await bot.lookAt(vec(center.x, stand.lookY, center.z), true);
          hit = await waitActionBar(mark, LOUNGE_RE, 6_000);
          aimDetail = `stand=(${stand.x.toFixed(1)},${stand.z.toFixed(1)}) lookY=${stand.lookY}`;
        }
        if (!hit) {
          const near = interactionsNear(center.x, center.z, 12).sort(
            (a, b) => a.position.distanceTo(bot.entity.position) - b.position.distanceTo(bot.entity.position)
          )[0];
          if (near) {
            await bot.lookAt(near.position.offset(0, 0.3, 0), true).catch(() => {});
            await ctx.sleep(250);
            bot._client.write("use_entity", {
              target: near.id,
              hand: "main_hand",
              location: { x: 0, y: 0.6, z: 0 },
              sneaking: false,
            });
            hit = await waitActionBar(mark, LOUNGE_RE, 10_000);
            aimDetail += ` use_entity->interaction#${near.id}`;
          }
        }
        await ctx.sleep(600);
        if (!hit) {
          recordModule(name, {
            actionBarHit: null,
            emptyInWindow: summarizeWindow(mark, LOUNGE_RE).empty,
            pass: false,
            detail: `FAIL: Aim HUD/着席案内のCompat表示未受信 placed(${placeDetail}) aim=${aimDetail} window=${JSON.stringify(summarizeWindow(mark, LOUNGE_RE))}`,
          });
          return "FAIL記録: Lounge Compat表示未受信（最終ステップでFAIL）";
        }
        const pass = finishModule(name, mark, LOUNGE_RE, `設置＋Aim/use_entity (${aimDetail})`);
        return pass ? `Lounge Compat受信: ${hit.text}` : "FAIL記録: 空パケット混入（最終ステップでFAIL）";
      } catch (err) {
        recordModule(name, { pass: false, detail: `FAIL: 例外 ${err.message}` });
        return `FAIL記録: ${err.message}（最終ステップでFAIL）`;
      }
    }, 240_000);

    await ctx.step("5. FuguRaid: /raid test移動＋リフト盤右クリックのCompat表示", async () => {
      const name = "FuguRaid";
      if (!results[name].enabledByPlugins) {
        recordModule(name, { pass: false, detail: "SKIP: plugins一覧に無くenableされていないため発火確認不可" });
        return "FAIL記録: FuguRaid 未enableのためスキップ（最終ステップでFAIL）";
      }
      const mark = actionBarPackets.length;
      try {
        await rcon(`effect give ${BOT1} minecraft:resistance 600 4 true`);
        await ensureCommandGap();
        const heardMark = heard.length;
        sendChat(`/raid test ${RAID_SEED}`);
        const joined = await waitHeard(heardMark, /レイドへ移動しました/, 240_000);
        if (!joined) {
          recordModule(name, {
            actionBarHit: null,
            emptyInWindow: summarizeWindow(mark, RAID_RE).empty,
            pass: false,
            detail: "FAIL: /raid test の「レイドへ移動しました」が240秒以内に受信できませんでした",
          });
          return "FAIL記録: Raidワールド移動失敗（最終ステップでFAIL）";
        }
        await ctx.sleep(800);
        await ensureCommandGap();
        const mapMark = heard.length;
        sendChat("/raid map");
        // /raid map の複数行が出揃うまで heard を直接見る（elevator= と extract= の両方）。
        let mapLines = heard.slice(mapMark).map((e) => e.text);
        {
          const deadline = Date.now() + 30_000;
          while (Date.now() < deadline) {
            mapLines = heard.slice(mapMark).map((e) => e.text);
            if (mapLines.some((l) => l.includes("elevator=")) && mapLines.some((l) => l.includes("extract="))) break;
            await ctx.sleep(200);
          }
        }
        const field = (line, key) => {
          const m = String(line).match(new RegExp(`${key}=([^\\s]+)`));
          return m ? m[1] : null;
        };
        const elevators = [];
        for (const line of mapLines) {
          if (line.includes("elevator=") && field(line, "elevator")) {
            const [ex, ey, ez] = field(line, "elevator").split(",").map(Number);
            elevators.push({
              floor: Number(field(line, "floor")),
              x: ex,
              y: ey,
              z: ez,
              up: field(line, "up") === "true",
            });
          }
        }
        const lift1 = elevators.find((e) => e.floor === 0 && e.up) || elevators.find((e) => e.floor === 0);
        if (!lift1 || !Number.isFinite(lift1.x)) {
          recordModule(name, {
            actionBarHit: null,
            emptyInWindow: summarizeWindow(mark, RAID_RE).empty,
            pass: false,
            detail: `FAIL: /raid map から1Fリフト座標を取得できませんでした lines=${mapLines.slice(0, 8).join(" | ")}`,
          });
          return "FAIL記録: Raidリフト座標不明（最終ステップでFAIL）";
        }
        ctx.note(`raid lift1=${lift1.x},${lift1.y},${lift1.z} up=${lift1.up} elevators=${elevators.length}`);

        // 空手で盤を右クリックする（Lounge設置アイテム等を手に持たない）
        await rcon(`clear ${BOT1}`);
        await ctx.sleep(300);
        await rcon(
          `execute in minecraft:fugu_raid run tp ${BOT1} ${lift1.x + 0.5} ${lift1.y + 1} ${lift1.z - 1.2} 0 35`
        );
        await untilNear(lift1.x + 0.5, lift1.y + 1, lift1.z - 1.2, 3.5, 15_000, "raid lift tp");
        await ctx.sleep(1_100);
        const padBlock =
          bot.blockAt(vec(lift1.x, lift1.y, lift1.z)) || bot.blockAt(vec(lift1.x, lift1.y - 1, lift1.z));
        if (!padBlock) {
          recordModule(name, {
            actionBarHit: null,
            emptyInWindow: summarizeWindow(mark, RAID_RE).empty,
            pass: false,
            detail: `FAIL: リフト盤ブロックがクライアント未ロード (${lift1.x},${lift1.y},${lift1.z})`,
          });
          return "FAIL記録: Raidリフト盤未ロード（最終ステップでFAIL）";
        }
        await bot.lookAt(vec(lift1.x + 0.5, lift1.y + 0.1, lift1.z + 0.5), true);
        await bot.activateBlock(padBlock);
        ctx.note(`raid padBlock=${padBlock.name} at ${padBlock.position}`);
        const hit = await waitActionBar(mark, RAID_RE, 25_000);
        await ctx.sleep(800);
        if (!hit) {
          recordModule(name, {
            actionBarHit: null,
            emptyInWindow: summarizeWindow(mark, RAID_RE).empty,
            pass: false,
            detail: `FAIL: リフト盤右クリック後のCompat表示未受信 pad=${padBlock.name} window=${JSON.stringify(summarizeWindow(mark, RAID_RE))}`,
          });
          return "FAIL記録: Raid Compat表示未受信（最終ステップでFAIL）";
        }
        const pass = finishModule(name, mark, RAID_RE, `/raid test ${RAID_SEED}移動 + リフト盤右クリック`);
        return pass ? `Raid Compat受信: ${hit.text}` : "FAIL記録: 空パケット混入（最終ステップでFAIL）";
      } catch (err) {
        recordModule(name, { pass: false, detail: `FAIL: 例外 ${err.message}` });
        return `FAIL記録: ${err.message}（最終ステップでFAIL）`;
      }
    }, 420_000);

    await ctx.step("6. 最終判定: 4モジュール全て pass の場合のみ成功", async () => {
      const summary = summarizeModules();
      ctx.note(`FINAL ${summary}`);
      const failed = MODULES.filter((n) => !results[n].pass);
      if (failed.length > 0) {
        throw new Error(`B-272 Core非配置スモーク FAIL（未達モジュール: ${failed.join(", ")}）: ${summary}`);
      }
      return `全4モジュール enable＋非空Compat表示受信＋空0件: ${summary}`;
    }, 60_000);
  } finally {
    try {
      await rcon("raid end");
    } catch (err) {
      ctx.note(`raid end cleanup: ${err.message}`);
    }
    if (platform) {
      try {
        await rcon(
          `kill @e[type=minecraft:zombie,x=${platform.x1},y=${platform.y - 2},z=${platform.z1},dx=66,dy=8,dz=66]`
        );
      } catch (err) {
        ctx.note(`kill pack zombies: ${err.message}`);
      }
    }
    for (const cmd of [`fugupotion clear ${BOT1}`, `effect clear ${BOT1}`, `clear ${BOT1}`]) {
      try {
        await rcon(cmd);
      } catch (err) {
        ctx.note(`cleanup ${cmd}: ${err.message}`);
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
      } else if (baselineBot1Op === false || bot1OppedByScenario) {
        await rcon(`deop ${BOT1}`);
      }
    } catch (err) {
      ctx.note(`restore op ${BOT1}: ${err.message}`);
    }
  }
}
