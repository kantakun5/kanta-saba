// B-251: ボス×生活職 相互循環（Slice1/2A/2B・ゲート既定OFF）の2-Botライブ検証。
// hunt-participation.mjs の手順（fugubot1/fugubot2 アリーナ内・fugubot3 圏外）を踏襲し、
// チョガス討伐で参加者へ届くボス残滓「虚無の残滓」のメール通知と /fugu claim 受領
// （PDC fugu_bosslife:residue_id=chogath_void_residue）、および config 既定OFF の
// ボス料理・王殺し霊薬ゲート拒否を検証する。configSwaps は付けない（既定OFFのまま検証）。
// 未実行: 本シナリオは作成時点で構文チェックのみ。ライブ実行はスロット予約後に指揮官が行う。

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
        for (const [bot, x, z] of [
          [bot1, 18000.5, 18000.5],
          [bot2, 18004.5, 18000.5],
          [bot3, 18000.5, 18060.5],
        ]) {
          await hunt.tpWorld(bot, x, 180, z);
          // 前回実行・別シナリオの残滓/素材スタックを落とし、claim後のPDC判定を素直にする
          // （メールボックス自体は消えないため、今回の討伐通知は seen/waitMessage で別途確認する）。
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
        return "2 inside + 1 outside; jobs ready";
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
        await hunt.tpBoss(bot1, 4, 0);
        await hunt.tpBoss(bot2, -4, 0);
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
        return "fugubot2 used /js1 inside";
      },
      30_000
    );

    await ctx.step(
      "damage and defeat boss",
      async () => {
        for (let i = 0; i < 3; i += 1) {
          await hunt.rcon(
            "execute at fugubot1 run damage @e[tag=fugu_hunt_boss,limit=1,distance=..12] 10 minecraft:player_attack by fugubot1"
          );
          await ctx.sleep(1_200);
        }
        const reward1 = ctx.bots.waitMessage(bot1, (text) => text.includes("報酬: "), 30_000);
        const reward2 = ctx.bots.waitMessage(bot2, (text) => text.includes("報酬: "), 30_000);
        const damageMvp = ctx.bots.waitMessage(
          bot1,
          (text) => text.includes("ダメージMVP追加"),
          30_000
        );
        const supportMvp = ctx.bots.waitMessage(
          bot2,
          (text) => text.includes("支援MVP追加"),
          30_000
        );
        // 残滓メール通知（必須）。致死ダメージ前に待ちを登録し、失敗時に誰宛か分かるよう包む。
        const residueMail = (bot, name) =>
          ctx.bots
            .waitMessage(bot, (text) => isResidueMail(text), 45_000)
            .catch((err) => {
              throw new Error(`${name} residue mail (${RESIDUE_DISPLAY}): ${err.message}`);
            });
        const residue1 = residueMail(bot1, "fugubot1");
        const residue2 = residueMail(bot2, "fugubot2");
        await hunt.rcon(
          "execute at fugubot1 run damage @e[tag=fugu_hunt_boss,limit=1,distance=..12] 1000 minecraft:player_attack by fugubot1"
        );
        const [r1, r2, dm, sm, res1, res2] = await Promise.all([
          reward1,
          reward2,
          damageMvp,
          supportMvp,
          residue1,
          residue2,
        ]);
        ctx.note(`reward1: ${r1}`);
        ctx.note(`reward2: ${r2}`);
        ctx.note(`damageMvp: ${dm}`);
        ctx.note(`supportMvp: ${sm}`);
        ctx.note(`residue1: ${res1}`);
        ctx.note(`residue2: ${res2}`);
        // 個数（×N）は初回1+MVP+1=×2 が想定だが、MVP判定・並び・日次上限・再実行時の
        // 25%抽選で変動しうるため、通知の受信（×1以上）を必須とし、×2は記録のみに留める。
        for (const [name, line] of [
          ["fugubot1", res1],
          ["fugubot2", res2],
        ]) {
          const n = residueCount(line);
          if (n === 2) {
            ctx.note(`${name} residue x2（想定どおり: 初回確定1＋MVP+1）`);
          } else if (n !== null && n >= 1) {
            ctx.note(
              `${name} residue x${n}（通知は確認済み。x2でない理由はMVP判定/日次上限/再実行時抽選で変動しうるため失敗扱いにしない）`
            );
          } else {
            ctx.note(`${name} residue count を文言から読めませんでしたが通知文字列で確認済み: ${line}`);
          }
        }
        return `${r1} | ${r2} | ${dm} | ${sm} | residue1=${res1} | residue2=${res2}`;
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
