// B-302 残検証フィクスチャ: 非OP fugubot1 が lumber ミニオンを設置して永続化する。
// 後続の b302-life-xp-live.mjs がこのミニオンを使うため、クリーンアップは一切しない
// （ミニオン除去・forceload 解除・ブロック消去・deop はしない。bot 退出は
//  live-test ランナーの ctx.bots.disconnect に任せる）。
//
// 固定座標（検証スロット隔離ワールド）:
//   ミニオン設置先 = (10030, 150, 10000)
//   石の床         = (10030, 149, 10000)（上面に player_head を設置する）
//   準備範囲       = x 10027..10033 / z 9997..10003（床 y=149、空気 y=151..152）
// y=150 は既存ミニオンを消さないため全消ししない。
//
// 設置成功そのものが place-permissions=false の実機証拠を兼ねる:
// このシナリオは fugubot1 を OP にしない（op コマンドを送らない）。
// 実行前に指揮官が fugubot1 を非OPへ戻しておくことが証拠の前提（deop は本シナリオではしない）。
//
// 作法の出典: price-table.mjs（axminions give -> player_head 装備 -> 床への
// block_place（direction=1, cursorY=1）、設置後 blockAt / 近傍エンティティ確認、
// RCON 応答の strip、ctx.step / ctx.note、検証パスの拒否ガード）。

import path from "node:path";

export const budgetMs = 2 * 60 * 1000;

const BOT = "fugubot1";
// 固定座標 (10030, 150, 10000)。床は石 (10030,149,10000)。
const MINION_AT = { x: 10030, y: 150, z: 10000 };
const FLOOR_AT = { x: 10030, y: 149, z: 10000 };
// 準備範囲（床・空気とも同範囲。y=150 には触れない）。
const PAD = { x1: 10027, z1: 9997, x2: 10033, z2: 10003 };
// 設置対象ブロックの隣に立たせる位置（床面 y=149 の上、y=150）。
const STAND = { x: 10028.5, y: 150, z: 10000.5 };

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

export async function run(ctx) {
  assertVerify(process.env.FUGU_SERVER);
  let bot = null;
  let seq = 1;

  async function rcon(command) {
    return strip(await ctx.rcon.command(command));
  }

  // RCON 失敗応答の検出（成功応答の文言には依存しない）。
  function assertRconOk(command, reply) {
    if (/unknown command|不明なコマンド|failed|失敗|error|エラー|cannot|できません|invalid|無効/i.test(reply)) {
      throw new Error(`${command} -> ${reply.slice(0, 240)}`);
    }
    return reply;
  }

  async function rconOk(command) {
    return assertRconOk(command, await rcon(command));
  }

  function vec(x, y, z) {
    const Vec = bot.entity.position.constructor;
    return new Vec(x, y, z);
  }

  function countItem(name) {
    return bot.inventory
      .items()
      .filter((item) => item && item.name === name)
      .reduce((sum, item) => sum + item.count, 0);
  }

  async function until(label, fn, timeoutMs = 8_000, intervalMs = 200) {
    const deadline = Date.now() + timeoutMs;
    let lastErr = "";
    while (Date.now() < deadline) {
      try {
        const val = await fn();
        if (val) return val;
      } catch (err) {
        lastErr = err && err.message ? err.message : String(err);
      }
      await ctx.sleep(intervalMs);
    }
    throw new Error(`timeout waiting for ${label}${lastErr ? `: ${lastErr}` : ""}`);
  }

  async function clearHotbar() {
    await rconOk(`clear ${BOT}`);
    await until(
      `${BOT} inventory empty`,
      () => bot.inventory.items().length === 0,
      8_000,
      200
    );
  }

  async function waitItem(name) {
    await until(
      `${name} in inventory`,
      () => countItem(name) >= 1,
      8_000,
      200
    );
  }

  // 設置確認: (10030,150,10000) の player_head、または同位置近傍のミニオン用スタンド。
  function placedMinion() {
    const block = bot.blockAt(vec(MINION_AT.x, MINION_AT.y, MINION_AT.z));
    if (block && block.name === "player_head") return { kind: "block", name: block.name };
    const stand = Object.values(bot.entities).find((entity) => {
      if (!entity || entity === bot.entity || !entity.position) return false;
      const dx = Math.abs(entity.position.x - (MINION_AT.x + 0.5));
      const dz = Math.abs(entity.position.z - (MINION_AT.z + 0.5));
      const dy = Math.abs(entity.position.y - MINION_AT.y);
      return dx < 1.6 && dz < 1.6 && dy < 2.5 && entity.name && entity.name !== "item";
    });
    if (stand) return { kind: "entity", name: stand.name };
    return null;
  }

  await ctx.step(
    "join fugubot1 (non-OP; this scenario never ops the bot)",
    async () => {
      bot = await ctx.bots.join(BOT, 90_000);
      bot.physicsEnabled = false;
      await ctx.sleep(800);
      await rconOk(`gamemode survival ${BOT}`);
      return String(bot.uuid);
    },
    100_000
  );

  await ctx.step(
    "prepare forceload and stone pad, stand beside target floor block",
    async () => {
      const replies = [];
      replies.push(await rconOk("forceload add 10020 9990 10045 10010"));
      replies.push(
        await rconOk(
          `fill ${PAD.x1} ${FLOOR_AT.y} ${PAD.z1} ${PAD.x2} ${FLOOR_AT.y} ${PAD.z2} minecraft:stone`
        )
      );
      // y=151..152 のみ空気にする。y=150（ミニオン設置層）には触れない。
      replies.push(
        await rconOk(
          `fill ${PAD.x1} 151 ${PAD.z1} ${PAD.x2} 152 ${PAD.z2} minecraft:air`
        )
      );
      replies.push(await rconOk(`tp ${BOT} ${STAND.x} ${STAND.y} ${STAND.z} 0 0`));
      await until(
        `${BOT} at stand position`,
        () => {
          const p = bot.entity && bot.entity.position;
          return (
            p &&
            Math.hypot(p.x - STAND.x, p.z - STAND.z) <= 1.2 &&
            Math.abs(p.y - STAND.y) <= 1.5
          );
        },
        6_000,
        120
      );
      ctx.note(`pad replies: ${replies.map((r) => r.slice(0, 120)).join(" | ")}`);
      return `forceload+stone floor y=${FLOOR_AT.y}+air y=151..152 ready; stand=(${STAND.x},${STAND.y},${STAND.z})`;
    },
    30_000
  );

  await ctx.step(
    "give lumber minion and place player_head at (10030,150,10000) as non-OP",
    async () => {
      await clearHotbar();
      const gave = await rcon(`axminions give ${BOT} lumber 1`);
      ctx.note(`axminions give lumber: ${gave.slice(0, 180)}`);
      if (/disabled|拒否|unknown|不明/i.test(gave)) throw new Error(gave.slice(0, 300));
      await waitItem("player_head");
      const head = bot.inventory.items().find((item) => item && item.name === "player_head");
      if (!head) {
        throw new Error(
          `player_head not equipable; inventory=[${bot.inventory.items().map((i) => i.name).join(",")}]`
        );
      }
      await bot.equip(head, "hand");

      const floorBlock = bot.blockAt(vec(FLOOR_AT.x, FLOOR_AT.y, FLOOR_AT.z));
      const floorName = floorBlock ? floorBlock.name : "none";
      if (!floorBlock || floorBlock.name !== "stone") {
        throw new Error(`floor block at (${FLOOR_AT.x},${FLOOR_AT.y},${FLOOR_AT.z}) is ${floorName}, want stone`);
      }
      try {
        await bot.lookAt(floorBlock.position.offset(0.5, 1, 0.5), true);
      } catch (err) {
        ctx.note(`look floor: ${err.message}`);
      }
      // price-table.mjs の設置作法を流用: 床ブロックへ block_place（direction=1=上面）。
      seq += 1;
      bot._client.write("block_place", {
        hand: "main_hand",
        location: floorBlock.position,
        direction: 1,
        cursorX: 0.5,
        cursorY: 1,
        cursorZ: 0.5,
        insideBlock: false,
        worldBorderHit: false,
        sequence: seq,
      });

      const placed = await until(
        "player_head at (10030,150,10000)",
        () => placedMinion(),
        15_000,
        250
      ).catch((err) => {
        const block = bot.blockAt(vec(MINION_AT.x, MINION_AT.y, MINION_AT.z));
        const blockName = block ? block.name : "none";
        const names = Object.values(bot.entities)
          .filter((entity) => entity && entity !== bot.entity && entity.name)
          .map((entity) => entity.name)
          .slice(0, 8)
          .join(",");
        throw new Error(
          `lumber minion not placed at (${MINION_AT.x},${MINION_AT.y},${MINION_AT.z}); block=${blockName} entities=${names || "none"} (${err.message})`
        );
      });

      // 設置直後の保存を促す猶予（AxMinions 側の永続化待ち）。
      await ctx.sleep(1_500);
      const after = bot.blockAt(vec(MINION_AT.x, MINION_AT.y, MINION_AT.z));
      const afterName = after ? after.name : "none";
      ctx.note(
        `placed lumber minion at (${MINION_AT.x},${MINION_AT.y},${MINION_AT.z}) kind=${placed.kind} name=${placed.name} blockAfter=${afterName}; ` +
          `placed by non-OP ${BOT} (this scenario sent no op command) on stone floor (${FLOOR_AT.x},${FLOOR_AT.y},${FLOOR_AT.z}); no cleanup (fixture for b302-life-xp-live)`
      );
      return `player_head placed at (${MINION_AT.x},${MINION_AT.y},${MINION_AT.z}) via ${placed.kind}:${placed.name}; block=${afterName}; non-OP placement`;
    },
    45_000
  );
}
