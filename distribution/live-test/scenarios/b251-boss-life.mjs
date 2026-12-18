// B-251: ボス×生活職 相互循環（Slice1/2A/2B・ゲート既定OFF）の2-Botライブ検証。
// hunt-participation.mjs の手順（fugubot1/fugubot2 アリーナ内・fugubot3 圏外）を踏襲し、
// チョガス討伐で参加者へ届くボス残滓「虚無の残滓」のメール通知と /fugu claim 受領
// （PDC fugu_bosslife:residue_id=chogath_void_residue）、および config 既定OFF の
// ボス料理・王殺し霊薬ゲート拒否を検証する。configSwaps は付けない（既定OFFのまま検証）。
// 前提: アリーナは検証スロットの hunt-state.yml に永続化された専用コロシアム
//   （ワールド fugu_hunt_arena・中心 0.5,64,0.5）とする。参加判定は inArena() のプレイヤーのみのため、
//   fugubot1/fugubot2 は上書きワールド18000座標へのtpではなく /hunt join で入場させる
//   （hunt-participation の18000前提は現行スロット状態と合わないため本シナリオで是正）。
// 前提（P3-4・運用）: 同一スロットで同一シナリオを2回連続実行する場合は、run間（Paper停止中）に
//   検証スロットの plugins/FuguRpg/hunt-residue.yml を削除し、pending が空であることを確認してから
//   次runを実行する前提とする（残滓の日次上限・初回確定をリセットし、2回目も「初回確定1以上＋両ボットの
//   報酬・残滓通知」が届く）。起動中削除はメモリ状態から書き戻され無効になるため必ず停止中に消す。
//   クリーンにしないまま同一日に再実行すると日次上限/抽選で残滓メールが届かないことがある。
//   ※旧レイアウトの同名ディレクトリは新ビルドが検出して移行または書込拒否する
//     （検証スロットでは停止中に削除してクリーン化）。
// 実行結果は検証記録を参照。

import { createHunt } from "../lib/hunt-obs.mjs";

export const budgetMs = 16 * 60 * 1000;

const RESIDUE_ID = "chogath_void_residue";
const RESIDUE_DISPLAY = "虚無の残滓";
const RESIDUE_MATERIAL = "amethyst_shard";
const PDC_RESIDUE_KEY = "fugu_bosslife:residue_id";

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

// HuntResidueService の討伐時通知:
//   PREFIX + "ボス残滓「" + displayName + "」×" + n + " を郵便へ送りました: /fugu claim"
function isResidueMail(text) {
  const t = String(text ?? "");
  return (
    t.includes(`ボス残滓「${RESIDUE_DISPLAY}」`) &&
    t.includes("郵便へ送りました") &&
    t.includes("/fugu claim")
  );
}

function residueCount(text) {
  const m = String(text ?? "").match(/×\s*(\d+)/);
  return m ? Number(m[1]) : null;
}

function nbtSlotForMineflayerSlot(slot) {
  if (slot >= 36 && slot <= 44) return slot - 36; // hotbar
  if (slot >= 9 && slot <= 35) return slot; // main inventory
  if (slot >= 5 && slot <= 8) return 100 + (slot - 5); // armor
  return null; // offhand 等はスロット指定対象外（直接パスで代替する）
}

export async function run(ctx) {
  const hunt = createHunt(ctx);
  let bot1 = null;
  let bot2 = null;
  let bot3 = null;
  const seen = { bot1: [], bot2: [], bot3: [] };
  const listen = (key) => (message) => {
    seen[key].push(strip(message));
  };

  async function rcon(command) {
    return strip(await hunt.rcon(command));
  }

  // 残滓PDCの実読。主経路は b253-cooking-ingredients.mjs と同じ直接パス
  // （Inventory[{id:"minecraft:amethyst_shard"}]...residue_id）。同一基底の素の
  // amethyst_shard スタックが先頭にある場合に備え、スロット走査へフォールバックする。
  async function inventoryHasResidue(bot) {
    const seenParts = [];
    const direct = await rcon(
      `data get entity ${bot.username} Inventory[{id:"minecraft:${RESIDUE_MATERIAL}"}].components."minecraft:custom_data".PublicBukkitValues."${PDC_RESIDUE_KEY}"`
    );
    seenParts.push(`direct:${direct.slice(0, 160)}`);
    if (direct.includes(RESIDUE_ID)) return { found: true, last: seenParts.join(" | ") };
    const stacks = (bot.inventory && typeof bot.inventory.items === "function"
      ? bot.inventory.items()
      : []
    ).filter(Boolean);
    for (const stack of stacks) {
      const nbtSlot = nbtSlotForMineflayerSlot(stack.slot);
      if (nbtSlot === null) continue;
      const out = await rcon(
        `data get entity ${bot.username} Inventory[{Slot:${nbtSlot}b}].components."minecraft:custom_data".PublicBukkitValues."${PDC_RESIDUE_KEY}"`
      );
      seenParts.push(`slot${stack.slot}/${stack.name}:${out.slice(0, 120)}`);
      if (out.includes(RESIDUE_ID)) return { found: true, last: seenParts.join(" | ") };
    }
    return { found: false, last: seenParts.join(" | ") };
  }

  async function waitResidueInInventory(bot, timeoutMs) {
    const deadline = Date.now() + timeoutMs;
    let last = { found: false, last: "" };
    while (Date.now() < deadline) {
      last = await inventoryHasResidue(bot);
      if (last.found) return last;
      await ctx.sleep(400);
    }
    throw new Error(
      `${bot.username} residue PDC ${PDC_RESIDUE_KEY}=${RESIDUE_ID} not found in inventory ` +
        `(timeout=${timeoutMs}ms): ${last.last.slice(0, 600)}`
    );
  }

  async function claimResidue(bot, key) {
    const mark = seen[key].length;
    await hunt.say(bot, "/fugu claim");
    const deadline = Date.now() + 30_000;
    let claimLine = "";
    let emptyLine = "";
    while (Date.now() < deadline) {
      const lines = seen[key].slice(mark);
      // FuguCorePlugin.finishClaimUi: "郵便を N 件受け取りました claimStatus=CLAIMED ..."
      // （per-item の "claim claimStatus=CLAIMED ..." 通知も受領確定シグナルとして許容する）
      claimLine =
        lines.find(
          (t) =>
            (t.includes("郵便を") && t.includes("受け取りました")) ||
            t.includes("claimStatus=CLAIMED")
        ) || "";
      if (claimLine) break;
      emptyLine = lines.find((t) => t.includes("mailbox empty")) || "";
      if (emptyLine) break;
      await ctx.sleep(200);
    }
    if (emptyLine) {
      throw new Error(
        `${bot.username} /fugu claim returned mailbox empty although the residue mail was notified: ${emptyLine}`
      );
    }
    if (!claimLine) {
      const recent = seen[key].slice(mark).slice(-6).join(" | ");
      throw new Error(
        `${bot.username} /fugu claim completion not seen within 30s; saw=[${recent}]`
      );
    }
    ctx.note(`${bot.username} claim: ${claimLine}`);
    const pdc = await waitResidueInInventory(bot, 20_000);
    const shardCount = (bot.inventory.items() || [])
      .filter((it) => it && it.name === RESIDUE_MATERIAL)
      .reduce((sum, it) => sum + it.count, 0);
    return (
      `${bot.username} claimed [${claimLine}] residue PDC ok ` +
      `${RESIDUE_MATERIAL} x${shardCount} (${pdc.last.slice(0, 180)})`
    );
  }

  // 専用コロシアムへの入場。成功応答は「コロシアムへ移動した...」。
  // 失敗応答（「アリーナを用意できなかった」等）は述語のアリーナ/コロシアムに拾われうるため、
  // 応答文字列で失敗系を先に落とす。
  async function joinColosseum(bot) {
    const reply = String(
      await hunt.chat(
        bot,
        "/hunt join",
        (text) =>
          text.includes("コロシアム") || text.includes("アリーナ") || text.includes("移動した"),
        10_000
      )
    );
    const text = strip(reply);
    if (/用意できなかった|作成できなかった|外に|permission|権限がありません|できませんでした|失敗/.test(text)) {
      throw new Error(`/hunt join failed for ${bot.username}: ${text}`);
    }
    if (!text.includes("移動した")) {
      throw new Error(`unexpected /hunt join reply for ${bot.username}: ${text}`);
    }
    ctx.note(`${bot.username} /hunt join: ${text}`);
    return text;
  }

  async function confirmNearBoss(bot, timeoutMs = 6_000) {
    const deadline = Date.now() + timeoutMs;
    let last = "";
    while (Date.now() < deadline) {
      last = await rcon(
        `execute at ${bot.username} if entity @e[tag=fugu_hunt_boss,limit=1,distance=..12]`
      );
      if (/passed|成功/i.test(last)) return last;
      await ctx.sleep(300);
    }
    throw new Error(`${bot.username} not confirmed near boss: ${last.slice(0, 200)}`);
  }

  // tpBoss のtp自体（execute at @e[tag=fugu_hunt_boss] run tp）はワールド非依存だが、
  // hunt-obs 側の到着検証は18000座標固定のため、専用コロシアムではtp成功でも不成立になりうる。
  // その場合はコロシアム内でのボス近接をRCONで再確認して続行し、近接も取れなければ元のErrorを投げる。
  async function tpBossOrConfirm(bot, dx, dz) {
    try {
      return await hunt.tpBoss(bot, dx, dz);
    } catch (err) {
      let check = "";
      try {
        check = await confirmNearBoss(bot, 6_000);
      } catch {
        check = "";
      }
      if (check) {
        ctx.note(
          `${bot.username} tpBoss到着検証（18000座標固定）は不成立でしたが、コロシアム内でボス近接を確認したため続行します: ${err.message}`
        );
        return check;
      }
      throw err;
    }
  }

  // hunt.tpBoss の18000固定検証を経由せず、ボス近傍へのtpと近接確認だけを直接行う。
  // damageステップで両ボットを毎回ボス距離内へ戻してから与ダメージを与えるために使う。
  async function tpNearBossDirect(bot, dx, dz) {
    const reply = await rcon(
      `execute at @e[tag=fugu_hunt_boss,limit=1] run tp ${bot.username} ~${dx} ~ ~${dz}`
    );
    if (/no entity|Could not|Incorrect|Unknown|いません|見つかりません/i.test(reply)) {
      throw new Error(`tp near boss failed for ${bot.username}: ${reply}`);
    }
    await confirmNearBoss(bot, 6_000);
    return reply;
  }

  // damageコマンドの応答は必須条件にしない。`Applied ... damage` でなければ記録だけする
  // （距離外で execute が空振りした等を後から追えるようにする）。
  function noteDamageReply(label, reply) {
    const text = strip(reply);
    if (!/Applied .*damage/i.test(text)) {
      ctx.note(`${label} damage reply not "Applied ... damage" (record only): ${text.slice(0, 200)}`);
    }
    return text;
  }

  try {
    await ctx.step(
      "join three bots",
      async () => {
        bot1 = await hunt.joinBot("fugubot1");
        bot2 = await hunt.joinBot("fugubot2");
        bot3 = await hunt.joinBot("fugubot3");
        bot1.on("messagestr", listen("bot1"));
        bot2.on("messagestr", listen("bot2"));
        bot3.on("messagestr", listen("bot3"));
        return "fugubot1 fugubot2 fugubot3";
      },
      180_000
    );

    await ctx.step(
      "prepare arena and jobs",
      async () => {
        await hunt.rcon("difficulty easy");
        await hunt.rcon("hunt stop");
        // 前回実行・別シナリオの残滓/素材スタックを落とし、claim後のPDC判定を素直にする
        // （メールボックス自体は消えないため、今回の討伐通知は seen/waitMessage で別途確認する）。
        // fugubot3 だけ従来どおり圏外（上書きワールド18000付近）に置く。
        await hunt.tpWorld(bot3, 18000.5, 180, 18060.5);
        await hunt.rcon(`clear ${bot3.username}`);
        await hunt.heal(bot3, false);
        await hunt.rcon(`effect give ${bot3.username} minecraft:resistance 180 4 true`);
        await hunt.rcon(`effect give ${bot3.username} minecraft:fire_resistance 180 0 true`);
        // fugubot1/fugubot2 は専用コロシアムへ /hunt join で入場させる
        // （hunt.chat はBotごとにcommand gapを内部で待つため並列でよい）。
        const joins = await Promise.all([joinColosseum(bot1), joinColosseum(bot2)]);
        for (const bot of [bot1, bot2]) {
          await hunt.rcon(`clear ${bot.username}`);
          await hunt.heal(bot, false);
          await hunt.rcon(`effect give ${bot.username} minecraft:resistance 180 4 true`);
          await hunt.rcon(`effect give ${bot.username} minecraft:fire_resistance 180 0 true`);
        }
        await hunt.joinJob(bot1, "Hunter");
        await hunt.joinJob(bot2, "Crafter");
        await hunt.joinJob(bot3, "Crafter");
        await hunt.bind(bot2, "Crafter");
        await hunt.bind(bot3, "Crafter");
        return `2 inside via /hunt join (${joins.join(" | ")}) + 1 outside; jobs ready`;
      },
      180_000
    );

    await ctx.step(
      "hunt start chogath",
      async () => {
        const before = await rcon("hunt status");
        ctx.note(`status before: ${before}`);
        const reply = await rcon("hunt start chogath");
        if (!reply.includes("開始") || !reply.includes("participants=2")) {
          throw new Error(`hunt start failed: ${reply}`);
        }
        const status = await rcon("hunt status");
        ctx.note(`status after: ${status}`);
        if (!status.includes("アリーナ=2人")) {
          throw new Error(`participant count mismatch: ${status}`);
        }
        // tpBoss のtp自体はボス基準でワールド非依存のためコロシアム内でもそのまま使う。
        // hunt-obs側の到着検証だけ18000座標固定のため、tpBossOrConfirm で近接再確認にfallbackする。
        await tpBossOrConfirm(bot1, 4, 0);
        await tpBossOrConfirm(bot2, -4, 0);
        return `${reply} | ${status}`;
      },
      60_000
    );

    await ctx.step(
      "outside bot is not pulled into the arena",
      async () => {
        await ctx.sleep(1_500);
        const pos = bot3.entity && bot3.entity.position;
        if (!pos) throw new Error("fugubot3 position unknown");
        // bot3 は上書きワールド18000.5,18060.5配置のまま（bot1/bot2 は専用コロシアム）。
        // 中心18000.5,18000.5から約60離れているため <30 判定で圏外を確認できる。
        const dist = Math.hypot(pos.x - 18000.5, pos.z - 18000.5);
        if (dist < 30) {
          throw new Error(`fugubot3 was pulled in: dist=${dist.toFixed(1)}`);
        }
        return `fugubot3 stays outside dist=${dist.toFixed(1)}`;
      },
      20_000
    );

    await ctx.step(
      "outside skill does not count",
      async () => {
        await hunt.say(bot3, "/js1");
        await ctx.sleep(800);
        return "fugubot3 used /js1 outside";
      },
      30_000
    );

    await ctx.step(
      "inside support counts",
      async () => {
        await hunt.say(bot2, "/js1");
        await ctx.sleep(800);
        // /js1 は前回runの使用でクールダウン中（180秒）のことがあり支援カウントされない場合がある。
        // fugubot2 の報酬・残滓の資格は後段の与ダメージで担保するため、この成否は必須条件ではない。
        return "fugubot2 used /js1 inside (not required for eligibility; damage below guarantees it)";
      },
      30_000
    );

    await ctx.step(
      "damage and defeat boss",
      async () => {
        // MVP行は必須条件にせず、精算後に seen から拾って記録だけする（下記mark以降を参照）。
        const mark1 = seen.bot1.length;
        const mark2 = seen.bot2.length;
        for (let i = 0; i < 3; i += 1) {
          // 両ボット対称に、毎回ボス近傍へ再配置してから与ダメージを与える
          // （ボスの移動で distance=..12 から外れる場合に備える）。
          await tpNearBossDirect(bot1, 4, 0);
          noteDamageReply(
            "fugubot1",
            await hunt.rcon(
              "execute at fugubot1 run damage @e[tag=fugu_hunt_boss,limit=1,distance=..12] 10 minecraft:player_attack by fugubot1"
            )
          );
          // モブ無敵時間（約0.5秒）で fugubot2 の damage 5 が無効化されないよう、
          // fugubot1 のダメージ後に700〜900ms空けてから fugubot2 を近接再配置＋与ダメージする。
          // fugubot2 も確実にeligibleにする（/js1 のクールダウン有無に依存せず、両ボットが
          // 報酬・残滓の資格を得る）。ダメージMVPは fugubot1 になる想定だが、必須にはしない。
          await ctx.sleep(800);
          await tpNearBossDirect(bot2, -4, 0);
          noteDamageReply(
            "fugubot2",
            await hunt.rcon(
              "execute at fugubot2 run damage @e[tag=fugu_hunt_boss,limit=1,distance=..12] 5 minecraft:player_attack by fugubot2"
            )
          );
          await ctx.sleep(1_200);
        }
        // 必須待ちは4つだけ: 両ボットの報酬メッセージと両ボットの残滓メール通知。
        // （支援MVP追加/ダメージMVP追加の待ちは置かない。MVP有無でrunを落とさない。）
        const labeled = (promise, label) =>
          promise.catch((err) => {
            throw new Error(`${label}: ${err.message}`);
          });
        const reward1 = labeled(
          ctx.bots.waitMessage(bot1, (text) => text.includes("報酬: "), 30_000),
          "fugubot1 reward"
        );
        const reward2 = labeled(
          ctx.bots.waitMessage(bot2, (text) => text.includes("報酬: "), 30_000),
          "fugubot2 reward"
        );
        // 残滓メール通知（必須）。致死ダメージ前に待ちを登録し、失敗時に誰宛か分かるよう包む。
        const residueMail = (bot, name) =>
          labeled(
            ctx.bots.waitMessage(bot, (text) => isResidueMail(text), 45_000),
            `${name} residue mail (${RESIDUE_DISPLAY})`
          );
        const residue1 = residueMail(bot1, "fugubot1");
        const residue2 = residueMail(bot2, "fugubot2");
        // 致死ダメージも fugubot1 から（fugubot2 の最後のダメージを反映した後）。
        // 発動前にボス近傍へ再配置し、距離外で空振りしないようにする。
        await tpNearBossDirect(bot1, 4, 0);
        noteDamageReply(
          "fugubot1 lethal",
          await hunt.rcon(
            "execute at fugubot1 run damage @e[tag=fugu_hunt_boss,limit=1,distance=..12] 1000 minecraft:player_attack by fugubot1"
          )
        );
        const [r1, r2, res1, res2] = await Promise.all([reward1, reward2, residue1, residue2]);
        ctx.note(`reward1: ${r1}`);
        ctx.note(`reward2: ${r2}`);
        ctx.note(`residue1: ${res1}`);
        ctx.note(`residue2: ${res2}`);
        // MVP行は記録のみ。精算一式が揃った後に seen から拾う（付かなくても失敗扱いにしない）。
        await ctx.sleep(1_000);
        const dmLine =
          seen.bot1.slice(mark1).find((t) => t.includes("ダメージMVP追加")) ||
          "(なし: ダメージMVPは必須条件ではないため記録のみ)";
        const smLine =
          seen.bot2.slice(mark2).find((t) => t.includes("支援MVP追加")) ||
          "(なし: /js1 CD等で支援MVPが付かない場合は記録のみ)";
        ctx.note(`damageMvp(bot1, record only): ${dmLine}`);
        ctx.note(`supportMvp(bot2, record only): ${smLine}`);
        // 個数（×N）は初回確定1＋MVP+1で×2になりうるが、MVP有無（/js1 CD・ダメージMVP判定）で
        // ×1になり得るため、通知の受信（×1以上）を必須とし、×2は記録のみに留める。
        for (const [name, line] of [
          ["fugubot1", res1],
          ["fugubot2", res2],
        ]) {
          const n = residueCount(line);
          if (n === 2) {
            ctx.note(`${name} residue x2（初回確定1＋MVP+1）`);
          } else if (n !== null && n >= 1) {
            ctx.note(
              `${name} residue x${n}（通知は確認済み。x2でない理由はMVP有無/日次上限/再実行時抽選で変動しうるため失敗扱いにしない）`
            );
          } else {
            ctx.note(`${name} residue count を文言から読めませんでしたが通知文字列で確認済み: ${line}`);
          }
        }
        return `${r1} | ${r2} | residue1=${res1} | residue2=${res2} | damageMvp=${dmLine} | supportMvp=${smLine}`;
      },
      120_000
    );

    await ctx.step(
      "outside bot gets no reward or residue",
      async () => {
        await ctx.sleep(2_000);
        const rewards = seen.bot3.filter((text) => text.includes("報酬: "));
        const residues = seen.bot3.filter((text) => isResidueMail(text));
        if (rewards.length || residues.length) {
          throw new Error(
            `fugubot3 got reward/residue: rewards=[${rewards.join(" || ")}] residues=[${residues.join(" || ")}]`
          );
        }
        return "fugubot3 has no reward line and no residue mail";
      },
      20_000
    );

    await ctx.step(
      "claim residue via /fugu claim",
      async () => {
        const c1 = await claimResidue(bot1, "bot1");
        const c2 = await claimResidue(bot2, "bot2");
        return `${c1}; ${c2}`;
      },
      180_000
    );

    await ctx.step(
      "boss gates default OFF",
      async () => {
        const status = await rcon("cook admin status");
        ctx.note(`cook admin status: ${status}`);
        if (!/dishes=40(?!\d)/.test(status)) {
          throw new Error(`cook admin status must contain dishes=40: ${status.slice(0, 400)}`);
        }

        const cookGive = await rcon("cook admin give fugubot1 boss_ignis_grill");
        ctx.note(`cook admin give boss_ignis_grill: ${cookGive}`);
        if (!cookGive.includes("ボス料理は現在無効です")) {
          throw new Error(
            `boss dish gate expected "ボス料理は現在無効です", got: ${cookGive.slice(0, 400)}`
          );
        }
        if (cookGive.includes("付与しました")) {
          throw new Error(`boss dish was granted despite gate OFF: ${cookGive.slice(0, 400)}`);
        }

        const potionGive = await rcon("fugupotion give fugubot1 boss_slayer_guard");
        ctx.note(`fugupotion give boss_slayer_guard: ${potionGive.slice(0, 400)}`);
        // ゲートOFF時は PotionCommand が PotionTexts.unknownKind()（"種類が不正です。使えるのは ..."）を返す。
        const potionRejected =
          potionGive.includes("種類が不正です") || /不正|使えるのは/.test(potionGive);
        const potionGranted = /を渡しました|インベントリに入れました|付与/.test(potionGive);
        if (!potionRejected || potionGranted) {
          throw new Error(
            `boss potion gate expected rejection (unknownKind), got: ${potionGive.slice(0, 400)}`
          );
        }

        // 付与されていないことの補助確認（できる範囲で）。取得できなければ note に留めて失敗扱いにしない。
        await ctx.sleep(500);
        let inv = "";
        let invErr = "";
        try {
          inv = await rcon("data get entity fugubot1 Inventory");
        } catch (err) {
          invErr = err && err.message ? err.message : String(err);
        }
        if (inv) {
          const markers = [
            "boss_ignis_grill",
            "紅蓮の炭火焼き",
            "boss_slayer_guard",
            "王殺しの守り",
          ].filter((s) => inv.includes(s));
          if (markers.length) {
            throw new Error(
              `boss prep items unexpectedly in fugubot1 Inventory: ${markers.join(",")} inv=[${inv.slice(0, 500)}]`
            );
          }
          ctx.note(`fugubot1 Inventory にボス準備品マーカーなし (len=${inv.length})`);
        } else {
          ctx.note(`Inventory補助確認をスキップ: ${invErr}`);
        }

        return (
          `dishes=40 ok; cookGive=[${cookGive.slice(0, 160)}]; ` +
          `potionRejected ok; inventoryMarkers=${inv ? "absent" : "skipped"}`
        );
      },
      90_000
    );
  } finally {
    try {
      await hunt.rcon("hunt stop");
    } catch (err) {
      ctx.note(`hunt stop cleanup failed: ${err.message}`);
    }
  }
}
